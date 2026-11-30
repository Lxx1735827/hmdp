# W2-1 MyBatis-Plus 与分片分析

> 对应任务：`W2 / 鉴权与缓存 / W2-1`
>
> 目标：说明核心表落入哪个库表，验证广播表行为，并能独立走读一次 MyBatis-Plus 到 ShardingSphere 的调用链。

## 任务结论

1. MyBatis-Plus 负责实体映射、通用 CRUD 和逻辑 SQL 生成，不负责分库分表路由。
2. ShardingSphere 通过 JDBC 驱动接入，在 SQL 执行阶段完成解析、路由、改写和结果归并。
3. 当前配置包含 8 张分片表，每张逻辑表对应 `ds_0/ds_1` 下各 2 张实际表，共 4 个实际节点。
4. 当前配置声明 7 张广播表，广播表在每个数据源中保留一份完整物理表。
5. 当前没有配置绑定表；`tb_voucher_order` 与 `tb_voucher_order_router` 的现有分片规则不同，不能直接按绑定表优化当前 JOIN。
6. 当前 `broadcastTables` 采用单个逗号分隔字符串，不符合 ShardingSphere 5.3.2 的集合配置形式，属于需要优先修正和验证的配置风险。

## 核心链路

```text
Controller
  -> ServiceImpl<Mapper, Entity>
  -> BaseMapper CRUD
  -> MyBatis Mapper Proxy / SqlSession / Executor
  -> PreparedStatement
  -> ShardingSphereDriver
  -> 逻辑 SQL 解析与路由
  -> ds_0 / ds_1 实际 SQL
  -> MySQL 实际表
```

`application.yml` 使用：

```yaml
driver-class-name: org.apache.shardingsphere.driver.ShardingSphereDriver
url: jdbc:shardingsphere:classpath:shardingsphere.yaml
```

因此分片入口是 JDBC 连接层，不是 Service 层的拦截器或 MyBatis-Plus 插件。

## 产出索引

| 文档 | 内容 |
|---|---|
| [sharding-matrix.md](sharding-matrix.md) | 数据源映射、8 张分片表、7 张广播表、路由示例和设计风险 |
| [mybatis-plus-call-chain.md](mybatis-plus-call-chain.md) | MyBatis-Plus 调用链、真实业务方法和调试观察点 |
| [broadcast-verification.md](broadcast-verification.md) | 广播表定义、验证步骤、预期日志、失败排查和证据模板 |
| [broadcast-evidence-template.md](broadcast-evidence-template.md) | 可直接填写实测 SQL、日志和两个物理库结果的证据模板 |

## 验收对照

| 验收项 | 对应产出 | 状态 |
|---|---|---|
| 说明核心表落入哪个库表 | `sharding-matrix.md` | 已基于配置完成 |
| 说明 MyBatis-Plus 与 ShardingSphere 的边界 | 本文和 `mybatis-plus-call-chain.md` | 已完成 |
| 走读真实调用链 | `mybatis-plus-call-chain.md` | 已完成 |
| 验证广播表行为 | `broadcast-verification.md` | 验证方案已完成；运行结果需填入证据模板 |

## 使用说明

本文档中的“预期日志”是根据当前规则推导出的观察目标，不应替代真实运行日志。完成运行验证后，将实际输出填写到 `broadcast-evidence-template.md`，再据此更新学习计划表的任务状态和备注。
