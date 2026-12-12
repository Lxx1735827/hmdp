# Kafka 消息队列实现与使用

本文基于当前 `login` 分支源码整理，目标是说明项目中 Kafka 的真实接入方式、消息链路、可靠性措施和当前边界。文中“已实现”均以代码为准；README 中属于目标设计但代码尚未落地的能力，会单独标注。

## 1. 总体结论

项目中的 Kafka 当前承担两类职责：

| 场景 | Topic 用途 | 主要目标 |
| --- | --- | --- |
| 秒杀下单 | 将 Redis/Lua 扣减库存后的建单动作异步交给消费者 | 快速返回订单号，削峰并解耦 Redis 与 MySQL 写链路 |
| 秒杀券缓存失效 | 在券信息更新后通知所有应用实例清理本地和 Redis 缓存 | 多实例本地缓存广播失效，降低脏读窗口 |

整体结构如下：

```text
业务代码
  -> AbstractProducerHandler
  -> KafkaTemplate
  -> Kafka Broker
  -> @KafkaListener
  -> AbstractConsumerHandler
  -> 具体业务消费者
```

核心事实：

1. 生产端统一使用 JSON `KafkaTemplate` 发送 `MessageExtend<T>` 消息信封。
2. 消费端使用 `StringDeserializer` 接收原始 JSON，再由框架用 Fastjson 还原消息体和消息元数据。
3. 消费端关闭自动提交，使用 `manual_immediate` 手动 ACK。
4. 秒杀下单链路有 Redis 回滚和对账日志，但没有显式的 Kafka 重试 Topic、DLQ Topic、Outbox 或消息状态机。
5. 缓存失效链路有生产失败重试和 `.DLQ`，但 DLQ 消费者目前只记录审计日志和指标，不执行自动重放。

## 2. 模块与职责

### 2.1 MQ 框架模块

| 模块 | 关键类 | 当前职责 |
| --- | --- | --- |
| `hmdp-mq-common-framework` | `MessageExtend<T>` | 定义统一消息信封 |
| `hmdp-mq-producer-framework` | `AbstractProducerHandler` | 封装普通发送、带 key/header 发送、批量发送、同步等待、DLQ 发送和发送回调 |
| `hmdp-mq-consumer-framework` | `AbstractConsumerHandler` | 反序列化消息，编排消费前、消费中、成功和失败回调 |
| `hmdp-mq-consumer-framework` | `ConsumerAutoConfig` | 当前为空配置类，没有统一错误处理器、重试容器或 DLT 配置 |
| `hmdp-core-service` | `kafka.producer`、`kafka.consumer` | 业务消息定义、生产者和消费者实现 |

模块依赖关系：

```text
hmdp-core-service
  -> hmdp-mq-producer-framework
  -> hmdp-mq-consumer-framework
       -> hmdp-mq-common-framework
```

### 2.2 消息信封

`MessageExtend<T>` 的字段如下：

| 字段 | 含义 | 当前使用情况 |
| --- | --- | --- |
| `messageBody` | 实际业务消息体 | 必填 |
| `key` | Kafka 消息 key | 下单和缓存失效主链路使用无 key 的 `sendPayload`，因此通常为 `null` |
| `headers` | 业务头 | 缓存失效重试使用，读取 `retryCount` |
| `uuid` | 消息唯一标识 | 生产时自动生成；对账日志保存为 `message_id` |
| `producerTime` | 生产时间 | 消费端用于判断是否超过 10 秒延迟阈值 |

生产端支持两种主要写法：

```java
MessageExtend.of(payload);
MessageExtend.of(payload, key, headers);
```

消费端会从 JSON 根对象恢复 `messageBody`、`key`、`uuid` 和 `producerTime`，Kafka Record Header 则单独转换为 `Map<String, String>`。

## 3. 配置、Topic 与消费组

### 3.1 Spring Kafka 配置

配置位置：`hmdp-core-service/src/main/resources/application.yml`

| 配置 | 当前值 | 说明 |
| --- | --- | --- |
| `spring.kafka.bootstrap-servers` | `192.168.230.132:9092` | 当前开发 Broker 地址 |
| `producer.acks` | `all` | 等待 ISR 确认，但业务调用不等待发送 Future |
| `producer.retries` | `5` | Kafka Producer 客户端内部重试次数 |
| `enable.idempotence` | `true` | 开启生产者幂等 |
| `max.in.flight.requests.per.connection` | `5` | 与幂等生产者配合使用 |
| `producer.value-serializer` | `JsonSerializer` | 将消息信封序列化为 JSON |
| `consumer.group-id` | `create_voucher_order` | 秒杀下单消费者默认消费组 |
| `consumer.enable-auto-commit` | `false` | 关闭自动提交 |
| `consumer.auto-offset-reset` | `latest` | 无初始 offset 时从最新消息开始 |
| `consumer.value-deserializer` | `StringDeserializer` | 业务监听器接收 JSON 字符串 |
| `listener.ack-mode` | `manual_immediate` | 业务代码调用 ACK 后立即提交 |

### 3.2 Topic 命名规则

Topic 由前缀和逻辑名称拼接：

```text
${prefix.distinction.name:hmdp}-${逻辑 Topic}
```

前缀默认值为 `hmdp`，读取逻辑位于 `SpringUtil.getPrefixDistinctionName()`。

| 逻辑名称 | 默认实际 Topic | 生产位置 | 消费位置 |
| --- | --- | --- | --- |
| `seckill_voucher_topic` | `hmdp-seckill_voucher_topic` | `SeckillVoucherProducer` | `SeckillVoucherConsumer` |
| `seckill_voucher_cache_invalidation_topic` | `hmdp-seckill_voucher_cache_invalidation_topic` | `SeckillVoucherInvalidationProducer` | `SeckillVoucherInvalidationConsumer` |
| 缓存失效 Topic + `.DLQ` | `hmdp-seckill_voucher_cache_invalidation_topic.DLQ` | `AbstractProducerHandler.sendToDlq()` | `SeckillVoucherInvalidationDlqConsumer` |

### 3.3 消费组

| 消费者 | 消费组 | 消费语义 |
| --- | --- | --- |
| `SeckillVoucherConsumer` | `create_voucher_order` | 同一分组内竞争消费，一条下单消息通常由一个实例处理 |
| `SeckillVoucherInvalidationConsumer` | `hmdp-seckill_voucher_cache_invalidation-${random.uuid}` | 每个应用实例使用独立分组，实现广播 |
| `SeckillVoucherInvalidationDlqConsumer` | `hmdp-seckill_voucher_cache_invalidation_dlq-${random.uuid}` | 每个实例独立消费 DLQ，便于各实例审计 |

## 4. 秒杀下单消息链路

### 4.1 链路时序

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户请求
    participant O as VoucherOrderServiceImpl
    participant R as Redis/Lua
    participant P as SeckillVoucherProducer
    participant K as Kafka
    participant C as SeckillVoucherConsumer
    participant DB as MySQL

    U->>O: 发起秒杀
    O->>R: queryByVoucherId / loadVoucherStock
    O->>R: 原子校验并扣减库存
    R-->>O: beforeQty / changeQty / afterQty
    O->>O: 生成 orderId、traceId
    O->>P: sendPayload(SeckillVoucherMessage)
    P->>K: 异步发送消息信封
    O-->>U: 立即返回 orderId

    K-->>C: 消费消息
    C->>C: 检查消息延迟
    C->>DB: 幂等检查、扣库存、建订单、写路由、写对账日志
    C-->>K: 成功后手动 ACK
```

### 4.2 生产端

入口方法：`VoucherOrderServiceImpl.doSeckillVoucherV2()`。

处理步骤：

1. 查询秒杀券详情并确保 Redis 库存已加载。
2. 校验用户等级、城市等购买资格。
3. 生成 `orderId` 和 `traceId`。
4. 执行 `lua/seckillVoucher.lua`，原子完成：
   - 校验活动开始时间、结束时间和券状态；
   - 校验库存大于 0；
   - 校验用户是否已经占用购买资格；
   - 扣减 Redis 库存；
   - 将用户加入已购集合；
   - 写入 Redis 扣减流水。
5. 使用 Lua 返回的库存前后值构造 `SeckillVoucherMessage`。
6. 通过 `SeckillVoucherProducer.sendPayload()` 发送到下单 Topic。
7. 立即向调用方返回 `orderId`。

`SeckillVoucherMessage` 字段：

| 字段 | 含义 |
| --- | --- |
| `userId` | 下单用户 |
| `voucherId` | 秒杀券 ID |
| `orderId` | 预先分配的订单 ID |
| `traceId` | 本次库存操作追踪 ID |
| `beforeQty` | 扣减前库存 |
| `changeQty` | 本次扣减数量，当前为 1 |
| `afterQty` | 扣减后库存 |
| `autoIssue` | 是否自动发券；普通秒杀为 `false`，自动发券路径为 `true` |

发送方法返回 `CompletableFuture<SendResult<...>>`，但主业务没有调用 `get()` 或 `join()`。因此：

- 接口返回订单号时，只代表 Redis/Lua 扣减成功且消息已交给 Producer 客户端；
- 不代表 Broker 已完成复制、持久化和确认；
- Broker 最终发送失败时，依靠 Producer 的 `afterSendFailure` 回调做 Redis 回滚。

自动发券路径也会复用同一个 `SeckillVoucherProducer`，但消息中的 `autoIssue` 为 `true`。

### 4.3 生产失败补偿

`SeckillVoucherProducer.afterSendFailure()` 会调用 `RedisVoucherData.rollbackRedisVoucherData()`。

补偿动作：

1. 执行 `lua/seckillVoucherRollBack.lua`。
2. 删除 Redis 库存 Key，使下一次请求重新从数据库装载库存。
3. 当操作类型为 `YES` 时，将用户从已购集合移除。
4. 写入一条恢复类型 Redis 流水。
5. 默认最多尝试 3 次，起始退避 200 ms，最大 1000 ms，并增加约 15% 随机抖动。
6. 最终失败时写入 `tb_rollback_failure_log`，增加指标并调用回滚告警服务。

可选配置项没有显式写入 `application.yml`，当前使用代码默认值：

```text
seckill.rollback.retry.maxAttempts=3
seckill.rollback.retry.initialBackoffMillis=200
seckill.rollback.retry.maxBackoffMillis=1000
```

回滚告警服务支持短信/邮件开关，但默认关闭，当前实现主要输出告警日志。

### 4.4 消费端

监听器：`SeckillVoucherConsumer.onMessage()`。

消费流程：

```text
接收 JSON
  -> AbstractConsumerHandler.consumeRaw()
  -> 还原 MessageExtend<SeckillVoucherMessage>
  -> beforeConsume()
  -> doConsume()
  -> afterConsumeSuccess()
  -> 手动 ACK
```

#### 消费前延迟检查

`beforeConsume()` 使用 `producerTime` 计算消息已经等待的时间。超过 `MESSAGE_DELAY_TIME = 10000 ms` 时：

1. 回滚 Redis 库存和用户占位。
2. 写入 `LogType.RESTORE + BusinessType.TIMEOUT` 对账日志。
3. 返回 `false`，不再执行建单。
4. 外层监听器仍然执行 ACK，因此该消息不会被重新消费。

这条规则本质上是在消费端丢弃过晚消息，避免已经回滚库存后又补建订单。

#### 正常建单

`doConsume()` 调用 `VoucherOrderServiceImpl.createVoucherOrderV2()`。该方法同时使用：

- `@RepeatExecuteLimit(name = SECKILL_VOUCHER_ORDER, keys = "#message.uuid")`
- `@Transactional(rollbackFor = Exception.class)`

数据库事务内执行：

1. 按 `voucherId + userId + 正常订单状态` 查询是否已有订单。
2. 若已存在，抛出 `VOUCHER_ORDER_EXIST`。
3. 执行 `stock = stock - 1 WHERE voucher_id = ? AND stock > 0`。
4. 插入 `tb_voucher_order`。
5. 插入 `tb_voucher_order_router`，用于按订单 ID 反查用户和券。
6. 写入 Redis 订单短缓存，TTL 为 60 秒。
7. 写入 `LogType.DEDUCT + BusinessType.SUCCESS` 对账日志。

需要注意，Redis 订单缓存不是数据库事务的一部分。数据库最终回滚时，事务代码中的 Redis 写入不会自动回滚。

#### 消费成功后的异步动作

`afterConsumeSuccess()` 通过独立线程池执行以下非主流程动作：

1. 删除该用户对应的秒杀订阅 ZSet 成员。
2. 当 `autoIssue=true` 时发送自动发券通知。
3. 更新店铺 Top 买家日榜。

这些动作都各自捕获异常并记录警告，不再影响订单落库结果。

#### 消费失败补偿

`afterConsumeFailure()` 执行：

1. 默认回滚 Redis 库存并将用户移出已购集合。
2. 如果异常码是 `VOUCHER_ORDER_EXIST`，则保留用户占位，不执行移除。
3. 写入 `LogType.RESTORE + BusinessType.FAIL` 对账日志。
4. `AbstractConsumerHandler` 重新抛出异常。

因为重新抛出发生在手动 ACK 之前，该消息不会由业务代码提交 offset。后续是否重试、重试多少次以及最终如何处理，由 Spring Kafka 默认监听容器错误处理决定。项目当前没有自定义 `CommonErrorHandler`、消费者 DLT 或独立重试 Topic。

## 5. 缓存失效广播与 DLQ

### 5.1 使用场景

`VoucherServiceImpl.updateVoucher()` 在券或秒杀券信息更新后调用：

```java
seckillVoucherCacheInvalidationPublisher.publishInvalidate(voucherId, "update");
```

目的是让所有应用实例清理：

- Caffeine 本地缓存中的秒杀券详情；
- Redis 秒杀券详情缓存；
- Redis 秒杀券库存缓存；
- Redis 空值缓存。

### 5.2 发布端

`SeckillVoucherCacheInvalidationPublisher.publishInvalidate()`：

1. 删除当前实例的 Caffeine 本地缓存。
2. 删除 Redis 详情、库存和空值缓存。
3. 构造 `SeckillVoucherInvalidationMessage(voucherId, reason)`。
4. 发送到 `${prefix}-seckill_voucher_cache_invalidation_topic`。

当前实例先自行删除缓存，再发送广播，因此本地缓存不会等待消费者回来才失效。若消息最终发送失败，缓存已经被删除，重试处理的是“通知其他实例”这件事。

### 5.3 消费端广播

监听器：`SeckillVoucherInvalidationConsumer`。

消费组包含 `${random.uuid}`：

```text
hmdp-seckill_voucher_cache_invalidation-${random.uuid}
```

每个应用实例拥有不同消费组，因此每个实例都能收到同一条缓存失效消息。

消费动作在 `@ServiceLock(Write, UPDATE_SECKILL_VOUCHER_LOCK, keys = "#voucherId")` 保护下执行：

1. 删除当前实例 Caffeine 缓存。
2. 删除 Redis 秒杀券详情缓存。
3. 删除 Redis 库存缓存。
4. 删除 Redis 空值缓存。

该消费逻辑是幂等的，重复执行主要增加 Redis 请求。

### 5.4 生产失败重试

`SeckillVoucherInvalidationProducer.afterSendFailure()` 从消息 Header 读取 `retryCount`：

1. 未达到上限时，将 `retryCount + 1` 和 `lastError` 写回消息 Header。
2. 按 `initialBackoffMillis * 2^retryCount` 计算退避，最大 `maxBackoffMillis`。
3. 再次调用 `sendRecord()` 发送原 Topic。
4. 达到上限后调用 `sendToDlq()` 发送到 `.DLQ`。

默认配置：

```text
seckill.cache.invalidate.retry.maxAttempts=3
seckill.cache.invalidate.retry.initialBackoffMillis=200
seckill.cache.invalidate.retry.maxBackoffMillis=800
```

这里的 `maxAttempts=3` 表示最多进行 3 次重试发送，加上首次发送，总共可能尝试 4 次。

### 5.5 DLQ 消费

`SeckillVoucherInvalidationDlqConsumer` 监听：

```text
${prefix}-seckill_voucher_cache_invalidation_topic.DLQ
```

当前行为：

1. 解析消息信封和 `voucherId`。
2. 增加 Micrometer 指标。
3. 向名为 `AUDIT` 的 Logger 写入 DLQ 审计日志。
4. 手动 ACK。

当前没有自动重放、人工重放接口、DLQ 持久化表或补偿定时任务。Producer 中虽然有 `dlqReplayCount` 和 `DLQ_REPLAY_SUCCESS` 指标判断，但项目内没有代码设置 `dlqReplayCount=1`，因此该能力目前只是预留。

## 6. 可靠性机制矩阵

| 机制 | 秒杀下单 Topic | 缓存失效 Topic | 实际边界 |
| --- | --- | --- | --- |
| Producer `acks=all` | 已配置 | 已配置 | 客户端异步等待确认，业务主链路不阻塞等待 |
| Producer 客户端重试 | 已配置 5 次 | 已配置 5 次 | 属于 Kafka Producer 内部重试 |
| 业务发送失败回调 | 有，回滚 Redis | 有，指数退避重发 | 回调执行失败或进程崩溃时仍可能丢补偿 |
| DLQ | 没有显式配置 | 有 `.DLQ` | 下单消息没有 DLQ |
| Consumer 手动 ACK | 有 | 有 | 业务完成后才 ACK |
| 消费幂等 | 锁、数据库查询、订单主键 | 删除缓存本身幂等 | 没有独立消息去重表 |
| 事务 | MySQL 建单使用本地事务 | 不涉及数据库事务 | Redis 不在数据库事务内 |
| 超时消息 | 10 秒后回滚并 ACK | 不适用 | 超过阈值后不补建订单 |
| 对账 | 有 Redis 流水、订单和日志 | 不涉及 | 对账入口当前为手动接口 |
| 自动补偿 | Redis 回滚重试 | 生产发送重试 | 不是完整消息状态机 |

## 7. 对账与最终一致性

### 7.1 对账日志

表：`tb_voucher_reconcile_log`

关键字段：

| 字段 | 说明 |
| --- | --- |
| `id` | 日志主键，雪花 ID |
| `order_id` | 订单 ID |
| `user_id` | 用户 ID |
| `voucher_id` | 券 ID |
| `message_id` | `MessageExtend.uuid` |
| `before_qty/change_qty/after_qty` | 库存变化 |
| `trace_id` | Redis 操作流水 |
| `log_type` | `-1` 扣减，`1` 恢复 |
| `business_type` | 成功、超时、失败、取消 |
| `reconciliation_status` | 待处理、异常、不一致、一致 |

当前 SQL 中 `message_id` 只有普通索引 `idx_message_id`，没有唯一约束，因此该表不是严格意义上的消息去重表。

### 7.2 分片关系

| 表 | 数据库分片键 | 表分片键 |
| --- | --- | --- |
| `tb_voucher_order` | `user_id` | `voucher_id` |
| `tb_voucher_order_router` | `order_id` | `order_id` |
| `tb_voucher_reconcile_log` | `order_id` | `order_id` |

订单按用户和券分片，路由表与对账日志按订单 ID 分片，查询时可先通过路由表定位订单归属。

### 7.3 对账任务

入口：

```http
POST /voucher-order/reconciliation/task/all
```

`ReconciliationTaskServiceImpl` 会遍历所有秒杀券，并针对每个券执行：

1. 读取 Redis 扣减/恢复流水。
2. 找出“Redis 有扣减流水但数据库没有对应订单”的异常项。
3. 删除异常券的 Redis 库存缓存，触发下次重新装载。
4. 删除异常 trace 并从已购集合移除用户。
5. 读取待对账订单及数据库对账日志。
6. 将数据库日志缺失的 trace 回填到 Redis。
7. 根据日志数量和 trace 是否缺失，将订单标记为一致或异常。

当前没有 `@Scheduled` 自动调度，只能通过 HTTP 接口手动触发。

## 8. 指标与日志

### 8.1 缓存失效相关指标

| 指标 | 触发位置 |
| --- | --- |
| `seckill_invalidation_send_success` | 原 Topic 或 DLQ 发送成功 |
| `seckill_invalidation_send_failures` | 原 Topic 发送失败 |
| `seckill_invalidation_send_retries` | 触发重试 |
| `seckill_invalidation_send_dlq` | 消息进入 DLQ |
| `seckill_invalidation_send_dlq_failures` | DLQ 自身发送失败 |
| `seckill_invalidation_consume_failures` | 缓存失效消费异常 |
| `seckill_invalidation_dlq` | DLQ 消费者处理消息 |
| `seckill_invalidation_dlq_replay_skipped` | DLQ 载荷无效时跳过 |
| `seckill_invalidation_dlq_replay_success` | 预留指标，当前没有实际重放代码 |

### 8.2 Redis 回滚相关指标

| 指标 | 说明 |
| --- | --- |
| `seckill_rollback_retry_success` | 重试后回滚成功 |
| `seckill_rollback_retry_give_up` | 达到上限后放弃 |
| `seckill_rollback_failure` | 最终失败或重试耗尽 |

### 8.3 日志关键字

排查时优先搜索：

```text
kafka message send failed
kafka message consume failed
Redis回滚最终失败
保存对账日志失败
DLQ_PUBLISH
SECKILL_INVALIDATION_DLQ
发现Redis扣减流水存在，但DB订单不存在
```

## 9. 当前实现与 README 目标设计的差异

README 中的 Kafka 目标描述包含发布确认、完整重试退避、死信、延迟队列、消息状态机、停车场人工处置等能力。按当前源码，实际落地情况是：

| README 描述 | 当前源码状态 |
| --- | --- |
| 发布确认 | 配置了 `acks=all`，但业务发送不等待 Future |
| 指数退避重试 | 缓存失效生产失败有；秒杀下单发送失败直接回滚 |
| DLQ | 仅缓存失效生产失败有；下单 Topic 没有 |
| DLQ 自动/人工重放 | 没有，DLQ 消费者只审计 |
| 消息状态机 `PENDING -> SENT -> ACKED/FAILED` | 没有 |
| Outbox/可靠投递 | 没有 |
| 延迟队列 | 项目使用的是 Redisson 延迟队列，不是 Kafka 延迟 Topic |
| 消费幂等与去重 | 有锁、业务查询和主键约束，没有消息唯一键去重表 |
| 定时一致性校验 | 有对账实现，但没有自动调度 |
| parking-lot 异常消息人工处置 | 没有 |

因此，文档或面试表述应使用“异步消息 + 消费端补偿 + 对账日志”，不应把未被代码验证的能力描述成已完成。

## 10. 已知风险与待完善项

### 10.1 下单消息没有可靠投递闭环

接口返回成功早于 Broker 确认。若应用在 Lua 扣减成功后、Producer 回调前崩溃，或者回调补偿本身失败，当前没有 Outbox 或本地消息表负责恢复该消息。

### 10.2 下单 Topic 没有 DLQ

消费异常会重新抛出，依赖 Spring Kafka 默认错误处理，项目没有显式重试主题、DLQ Topic、错误分类或人工恢复入口。

### 10.3 幂等控制不是严格消息去重

`@RepeatExecuteLimit` 使用消息 UUID 加锁，但 `durationTime` 使用默认值 `0`，不会持久化成功标记。方法执行完成后的再次投递仍会进入业务方法，最终依赖：

- 同用户同券正常订单查询；
- 分布式锁；
- 订单主键。

### 10.4 DLQ 消息丢失原消息元数据

`AbstractProducerHandler.sendToDlq()` 会创建新的 `MessageExtend`：

```java
MessageExtend.of(payload);
```

因此 DLQ 消息会生成新的 `uuid` 和 `producerTime`，只保留 `dlqReason` Header，原消息 UUID、key 和其他 Header 不会保留。审计和关联原消息时需要额外依赖 `voucherId` 等业务字段。

### 10.5 DLQ 异步发送失败不可由外层捕获

缓存失效 Producer 最终执行的是：

```java
sendToDlq(topic, body, dlqReason);
```

该方法内部异步发送并返回 Future，外层 `try/catch` 只能捕获同步异常，无法等待 DLQ 发送 Future 完成。若 DLQ 异步发送失败，只能依赖发送回调中的指标和日志发现。

### 10.6 对账日志没有消息唯一约束

`idx_message_id` 是普通索引。如果后续需要把 `message_id` 用于去重，必须结合分片规则设计唯一约束或独立去重表，不能直接假设当前索引能阻止重复消费。

### 10.7 对账筛选条件可能包含全部待处理订单

`loadPendingOrders()` 当前条件为：

```java
.le(VoucherOrder::getCreateTime, now.plusMinutes(2))
```

这份条件会包含创建时间早于 `now + 2min` 的所有待处理订单，不是“只处理两分钟以前”的语义。若目标是等待消费完成后再对账，应改为与当前时间减去阈值比较。

### 10.8 Redis 外部副作用不在数据库事务内

建单事务中的 Redis 订单缓存写入不受 MySQL 回滚控制。后续若要进一步收紧一致性，需要把它们拆成事务提交后的动作，或增加补偿。

## 11. 源码索引

### 11.1 MQ 框架

- `hmdp-mq-framework/hmdp-mq-common-framework/src/main/java/org/javaup/message/MessageExtend.java`
- `hmdp-mq-framework/hmdp-mq-producer-framework/src/main/java/org/javaup/AbstractProducerHandler.java`
- `hmdp-mq-framework/hmdp-mq-consumer-framework/src/main/java/org/javaup/consumer/AbstractConsumerHandler.java`
- `hmdp-mq-framework/hmdp-mq-consumer-framework/src/main/java/org/javaup/consumer/ConsumerAutoConfig.java`

### 11.2 配置与常量

- `hmdp-core-service/src/main/resources/application.yml`
- `hmdp-common/src/main/java/org/javaup/constant/Constant.java`
- `hmdp-common/src/main/java/org/javaup/core/SpringUtil.java`

### 11.3 秒杀下单

- `hmdp-core-service/src/main/java/org/javaup/service/impl/VoucherOrderServiceImpl.java`
- `hmdp-core-service/src/main/java/org/javaup/kafka/producer/SeckillVoucherProducer.java`
- `hmdp-core-service/src/main/java/org/javaup/kafka/consumer/SeckillVoucherConsumer.java`
- `hmdp-core-service/src/main/java/org/javaup/kafka/message/SeckillVoucherMessage.java`
- `hmdp-core-service/src/main/java/org/javaup/kafka/redis/RedisVoucherData.java`
- `hmdp-core-service/src/main/resources/lua/seckillVoucher.lua`
- `hmdp-core-service/src/main/resources/lua/seckillVoucherRollBack.lua`

### 11.4 缓存失效

- `hmdp-core-service/src/main/java/org/javaup/cache/SeckillVoucherCacheInvalidationPublisher.java`
- `hmdp-core-service/src/main/java/org/javaup/cache/SeckillVoucherLocalCache.java`
- `hmdp-core-service/src/main/java/org/javaup/kafka/producer/SeckillVoucherInvalidationProducer.java`
- `hmdp-core-service/src/main/java/org/javaup/kafka/consumer/SeckillVoucherInvalidationConsumer.java`
- `hmdp-core-service/src/main/java/org/javaup/kafka/consumer/SeckillVoucherInvalidationDlqConsumer.java`
- `hmdp-core-service/src/main/java/org/javaup/kafka/message/SeckillVoucherInvalidationMessage.java`

### 11.5 对账与分片

- `hmdp-core-service/src/main/java/org/javaup/service/impl/VoucherReconcileLogServiceImpl.java`
- `hmdp-core-service/src/main/java/org/javaup/service/impl/ReconciliationTaskServiceImpl.java`
- `hmdp-core-service/src/main/java/org/javaup/controller/VoucherOrderController.java`
- `hmdp-core-service/src/main/resources/shardingsphere.yaml`
- `sql/hmdp_0.sql`

## 12. 本地排查建议

确认 Topic：

```bash
kafka-topics.sh \
  --bootstrap-server 192.168.230.132:9092 \
  --list
```

查看消费组：

```bash
kafka-consumer-groups.sh \
  --bootstrap-server 192.168.230.132:9092 \
  --describe \
  --group create_voucher_order
```

查看缓存失效消费者：

```bash
kafka-consumer-groups.sh \
  --bootstrap-server 192.168.230.132:9092 \
  --list
```

由于缓存失效消费组包含随机 UUID，每次应用启动都可能创建新消费组。排查时应按 `hmdp-seckill_voucher_cache_invalidation-` 前缀筛选。

手动触发全量对账：

```bash
curl -X POST http://localhost:8085/voucher-order/reconciliation/task/all \
  -H "authorization: <当前登录 Token>"
```

当前仓库没有 Kafka 相关自动化测试，建议后续至少补充：

1. 生产失败回调触发 Redis 回滚的单元测试。
2. 超时消息回滚并 ACK 的消费者测试。
3. 重复消息不重复建单的集成测试。
4. 缓存失效广播和多实例消费组测试。
5. 缓存失效发送重试、DLQ 投递和 DLQ 消费测试。
6. 对账任务在 Redis/数据库不一致场景下的测试。
