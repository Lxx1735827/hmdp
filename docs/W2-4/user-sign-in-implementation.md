# 用户签到实现分析

本文基于当前代码，说明用户签到的接口、鉴权、Redis 数据模型、签到统计口径和现有边界。初始化 SQL 中虽然存在 `tb_sign` 表定义，但当前签到链路不访问该表，运行时签到状态只保存在 Redis 中。

## 1. 源码位置

| 职责 | 源码 |
|---|---|
| 签到接口 | `hmdp-core-service/src/main/java/org/javaup/controller/UserController.java` |
| 签到业务 | `hmdp-core-service/src/main/java/org/javaup/service/impl/UserServiceImpl.java` |
| Redis Key | `hmdp-core-service/src/main/java/org/javaup/utils/RedisConstants.java` |
| MySQL 表定义 | `sql/hmdp_1.sql` |
| 登录鉴权 | `hmdp-core-service/src/main/java/org/javaup/utils/LoginInterceptor.java` |
| Token 解析与刷新 | `hmdp-core-service/src/main/java/org/javaup/utils/RefreshTokenInterceptor.java` |
| 拦截器注册 | `hmdp-core-service/src/main/java/org/javaup/config/MvcConfig.java` |

## 2. 接口定义

| 方法 | 路径 | 访问级别 | 返回 |
|---|---|---|---|
| `POST` | `/user/sign` | 登录 | `Result<Void>` |
| `GET` | `/user/sign/count` | 登录 | `Result<Integer>`，`data` 为连续签到天数 |

两个接口都没有请求参数，当前用户从 `UserHolder` 中获取。`UserHolder` 由 `RefreshTokenInterceptor` 根据请求头 `authorization` 中的 Token 查询 Redis 后写入，接口不能通过参数指定其他用户。

调用链如下：

```text
请求
  -> RefreshTokenInterceptor
      -> 读取 authorization
      -> 查询 login:token:{token}
      -> 写入 UserHolder，并刷新 Token TTL
  -> LoginInterceptor
      -> UserHolder 为空时返回 HTTP 401
  -> UserController
  -> UserServiceImpl
  -> Redis
```

## 3. Redis 数据模型

每个用户每个月使用一个 Redis String，并通过 BitMap 保存每天的签到状态：

```text
key: sign:{userId}:{yyyyMM}
value: BitMap
bit offset: dayOfMonth - 1
bit value: 1 表示已签到，0 表示未签到
```

例如用户 `5` 在 `2026-12` 的 Key 为：

```text
sign:5:202612
```

12 月 1 日对应 offset `0`，12 月 31 日对应 offset `30`。写入使用 Redis 的 `SETBIT`：

```text
SETBIT sign:5:202612 3 1
```

上述命令表示用户 `5` 在 12 月 4 日签到。

当前代码没有为签到 Key 设置 TTL，也没有发现定时清理逻辑，因此签到 Key 会持续保留。

初始化 SQL 中定义了 `tb_sign`，包含 `user_id`、`year`、`month`、`date` 和 `is_backup` 等字段。但当前 `UserServiceImpl.sign()` 和 `signCount()` 都没有访问该表，签到链路也没有使用对应的 Mapper，因此该表目前不是签到状态的运行时数据源。

## 4. 签到流程

`UserServiceImpl.sign()` 的处理步骤如下：

1. 从 `UserHolder` 获取当前用户 ID。
2. 使用 `LocalDateTime.now()` 获取当前年月日。
3. 按 `sign:{userId}:{yyyyMM}` 拼接 Key。
4. 以 `dayOfMonth - 1` 为 offset 执行 `SETBIT key offset 1`。
5. 返回成功结果。

签到操作是幂等的。同一天重复签到仍然把同一个 bit 写成 `1`，接口每次都会返回成功，但当前不会告知调用方“今天已经签到”。并发重复签到也只会落到同一个 bit，不需要额外加锁。

## 5. 连续签到统计

`UserServiceImpl.signCount()` 并不统计本月累计签到次数，而是统计截至今天的连续签到天数。

处理步骤如下：

1. 获取当前用户 ID 和当天日期。
2. 拼接当前月份的签到 Key。
3. 使用 `BITFIELD` 一次性读取本月 1 日到今天的 bit：

   ```text
   BITFIELD sign:{userId}:{yyyyMM} GET u{dayOfMonth} 0
   ```

4. 得到无符号整数 `num`。
5. 从最低位开始循环：
   - `num & 1 == 1`：当天已签到，计数加一；
   - `num & 1 == 0`：遇到未签到日期，立即结束；
   - 将 `num` 无符号右移一位，继续判断前一天。

由于 Redis BitMap 的 offset 越小，在 `BITFIELD GET` 得到的无符号整数中越靠高位，所以今天位于最低位。从最低位向高位遍历，正好等价于从今天向本月 1 日回溯。

例如今天为 4 日：

| 已签到日期 | 读取结果 `GET u4` | 返回 |
|---|---|---:|
| 1、2、3、4 | `1111`，十进制 `15` | 4 |
| 1、2、4 | `1101`，十进制 `13` | 1 |
| 1、3、4 | `1011`，十进制 `11` | 2 |
| 1、2、3 | `1110`，十进制 `14` | 0 |

最后一行说明：如果今天尚未签到，即使前几天连续签到，接口也返回 `0`。

## 6. 当前行为与边界

| 场景 | 当前行为 |
|---|---|
| 未登录或 Token 失效 | `LoginInterceptor` 返回 HTTP 401 |
| 当天重复签到 | 幂等成功，不返回“已签到”标识 |
| 当天未签到，查询连续天数 | 返回 `0` |
| 中间断签一天 | 连续天数从最近一次断签处截断 |
| 跨月 | 使用新的 `yyyyMM` Key，连续天数从新月份重新开始 |
| 用户 ID 来源 | 仅来自登录 Token 对应的 `UserHolder`，不接受客户端传入 |
| Redis 中没有当月 Key | `BITFIELD` 读取为 `0`，返回 `0` |
| Redis 数据丢失 | 签到历史随之丢失，当前代码没有数据库兜底 |
| MySQL | 初始化 SQL 定义了 `tb_sign`，但当前签到实现不读写该表 |
| 签到 Key 生命周期 | 没有 TTL，也没有清理任务 |
| 时间边界 | `LocalDateTime.now()` 使用 JVM 默认时区 |

需要注意，当前接口名 `sign/count` 容易被理解为“本月累计签到次数”，实际返回的是“截至今天的连续签到天数”。调用方和前端文案应按连续签到口径使用。

## 7. 可改进项

以下为分析结论，不代表当前代码已经实现：

1. 给签到 Key 增加合理的 TTL 或定时归档策略，避免长期累积。
2. 利用 `SETBIT` 返回的旧 bit 判断当天是否已经签到，并为接口返回明确的 `alreadySigned` 状态。
3. 使用显式的 `ZoneId` 或注入 `Clock`，避免多节点 JVM 时区不一致导致跨日、跨月判断偏差。
4. 如果业务需要累计次数、补签、明细查询或审计，应增加对应的统计接口和持久化方案，不能继续只依赖 Redis BitMap。
5. 当前 `NormalTest.testBitMap()` 只验证整数低位计数逻辑，建议补充 Redis BitMap 读写和接口级测试，覆盖重复签到、断签、当天未签到和跨月场景。

## 8. 结论

当前签到实现采用“每用户每月一个 BitMap”的轻量方案，签到写入和连续天数查询都由 Redis 完成。写入复杂度为 `O(1)`，连续天数查询只需要一次 `BITFIELD` 读取和最多 31 次整数位运算，适合当前按天签到场景。

最关键的业务口径是：`/user/sign/count` 返回连续签到天数，不是本月累计签到次数；今天没有签到时返回 `0`。
