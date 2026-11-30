# 分片与广播表矩阵

> 配置来源：`hmdp-core-service/src/main/resources/shardingsphere.yaml`
>
> 依赖版本：ShardingSphere `5.3.2`、MyBatis-Plus `3.5.7`

## 1. 数据源映射

| 逻辑数据源 | 物理数据库 | 连接位置 |
|---|---|---|
| `ds_0` | `hmdp_0` | `127.0.0.1:3306` |
| `ds_1` | `hmdp_1` | `127.0.0.1:3306` |

`ds_0/ds_1` 是 ShardingSphere 内部名称。实际执行 SQL 时，应用不会直接选择 `hmdp_0` 或 `hmdp_1`，而是先把逻辑 SQL 交给 ShardingSphere，再由路由结果选择连接。

## 2. 八张分片表

每张表都配置为 `ds_${0..1}.表名_${0..1}`，因此单张逻辑表有 4 个实际节点。

| 逻辑表 | 数据库分片键与规则 | 表分片键与规则 | 实际节点模式 | 说明 |
|---|---|---|---|---|
| `tb_seckill_voucher` | `voucher_id % 2` | `floor(voucher_id / 2) % 2` | `ds_*.tb_seckill_voucher_*` | 按券 ID 分散秒杀库存 |
| `tb_user` | `id % 2` | `floor(id / 2) % 2` | `ds_*.tb_user_*` | 按用户 ID 读写 |
| `tb_user_info` | `user_id % 2` | `floor(user_id / 2) % 2` | `ds_*.tb_user_info_*` | 按业务用户 ID 而不是物理主键路由 |
| `tb_user_phone` | `HASH_MOD(phone)` | `floor(abs(phone.hashCode()) / 2) % 2` | `ds_*.tb_user_phone_*` | 为手机号反查用户提供单分片路由 |
| `tb_voucher` | `id % 2` | `floor(id / 2) % 2` | `ds_*.tb_voucher_*` | 按优惠券 ID 分散 |
| `tb_voucher_order` | `user_id % 2` | `voucher_id % 2` | `ds_*.tb_voucher_order_*` | 库和表使用不同业务键 |
| `tb_voucher_order_router` | `HASH_MOD(order_id)` | `floor(order_id / 2) % 2` | `ds_*.tb_voucher_order_router_*` | 按订单 ID 建立路由索引 |
| `tb_voucher_reconcile_log` | `HASH_MOD(order_id)` | `floor(order_id / 2) % 2` | `ds_*.tb_voucher_reconcile_log_*` | 对账日志与订单路由保持一致 |

## 3. 路由计算示例

### 示例一：按用户 ID 查询用户

```text
id = 4
database = 4 % 2 = 0       -> ds_0
table = floor(4 / 2) % 2   -> tb_user_0
actual = ds_0.tb_user_0
```

```text
id = 5
database = 5 % 2 = 1       -> ds_1
table = floor(5 / 2) % 2   -> tb_user_1
actual = ds_1.tb_user_1
```

### 示例二：按手机号查询用户

`tb_user_phone` 的分片键是 `phone`，可以定位到一个实际节点：

```sql
SELECT user_id
FROM tb_user_phone
WHERE phone = ?
```

拿到 `user_id` 后再查询 `tb_user`，才能按 `id` 单分片命中。

当前 `UserServiceImpl.login` 拿到手机号后直接执行：

```sql
SELECT *
FROM tb_user
WHERE phone = ?
```

`phone` 不是 `tb_user` 的分片键，因此该查询会路由到 4 个实际表。功能可以正确，但多了一次全路由查询。

## 4. 七张广播表

配置中声明的逻辑广播表为：

| 广播表 | `hmdp_0` 实际表 | `hmdp_1` 实际表 |
|---|---|---|
| `tb_blog` | `tb_blog` | `tb_blog` |
| `tb_blog_comments` | `tb_blog_comments` | `tb_blog_comments` |
| `tb_follow` | `tb_follow` | `tb_follow` |
| `tb_rollback_failure_log` | `tb_rollback_failure_log` | `tb_rollback_failure_log` |
| `tb_shop` | `tb_shop` | `tb_shop` |
| `tb_shop_type` | `tb_shop_type` | `tb_shop_type` |
| `tb_sign` | `tb_sign` | `tb_sign` |

广播表的物理表名没有分片后缀：

```text
hmdp_0.tb_shop_type
hmdp_1.tb_shop_type
```

不是：

```text
hmdp_0.tb_shop_type_0
hmdp_1.tb_shop_type_1
```

广播表的典型行为：

- `INSERT / UPDATE / DELETE`：向每个数据源执行一次。
- `SELECT`：通常只选择一个数据源读取。
- 适合数据量较小、变更较少、多个分片需要共同使用的公共表。
- 不适合持续高速增长的订单、用户、日志类数据。

## 5. 分片表、广播表和绑定表的区别

| 类型 | 数据分布 | 查询特征 | 写入特征 |
|---|---|---|---|
| 分片表 | 不同数据行分散在不同节点 | 带分片键可单路由，缺键会全路由 | 一行数据只写一个实际节点 |
| 广播表 | 每个数据源都有一份完整数据 | 读操作通常选一个数据源 | 写操作发送到所有数据源 |
| 绑定表 | 多张分片表使用一致的关联分片规则 | 关联键命中时可做同分片本地 JOIN | 每张表仍只写自己的目标分片 |

当前项目没有配置 `bindingTables`。

`tb_voucher_order` 和 `tb_voucher_order_router` 不能直接绑定：

- `tb_voucher_order`：数据库按 `user_id`，表按 `voucher_id`。
- `tb_voucher_order_router`：数据库和表都按 `order_id`。
- 两者没有一致的关联分片规则，不能把相关行稳定放入同一物理分片。

## 6. 全路由不等于广播

### 全路由

分片表缺少分片键时，ShardingSphere 会查询多个实际分片：

```sql
SELECT *
FROM tb_user
WHERE phone = ?
```

四个 `tb_user_*` 中分别保存不同的用户，查询合并后仍可能得到一条记录。

### 广播表

`tb_shop_type` 在每个数据源都保存完整副本。写入时 ShardingSphere 会把同一逻辑写操作发往所有数据源。

因此：

- “查了所有分片”不一定说明是广播表。
- “每个库都有完整数据，并且写操作同步到每个库”才说明广播行为成立。

## 7. 配置风险与设计观察

### 风险一：广播表列表可能没有按七张表解析

当前配置是：

```yaml
broadcastTables:
  - tb_blog,tb_blog_comments,tb_follow,tb_rollback_failure_log,tb_shop,tb_shop_type,tb_sign
```

ShardingSphere 5.3.2 期望集合中的每个元素是一张表。上述 YAML 只产生一个字符串元素，可能被当成一张名称包含逗号的表。

建议在运行验证前改为：

```yaml
broadcastTables:
  - tb_blog
  - tb_blog_comments
  - tb_follow
  - tb_rollback_failure_log
  - tb_shop
  - tb_shop_type
  - tb_sign
```

修正后必须以实际写操作和两个物理库查询为准，不能只看应用能否启动。

### 风险二：跨库写入不能默认视为 XA 原子事务

`createUserWithPhone` 一次写入三张逻辑表：

- `tb_user` 按 `id` 路由。
- `tb_user_info` 按 `user_id` 路由。
- `tb_user_phone` 按 `phone` 哈希路由。

前两张表通常会因为相同的用户维度进入同一数据库，但 `tb_user_phone` 可能进入另一个数据库。当前配置没有声明 XA 或 Seata 等分布式事务规则，因此不能仅凭方法上的 `@Transactional` 断定三个库表具备跨库原子性。

### 风险三：不按分片键查询会放大数据库访问

典型待优化点：

```text
UserServiceImpl.login:
  tb_user WHERE phone = ?          -> 四表全路由

UserController.info:
  tb_user_info WHERE id = ?        -> 四表全路由
```

可优先使用：

```text
tb_user_phone WHERE phone = ?
tb_user_info WHERE user_id = ?
```

前者按 `phone` 路由，后者按 `user_id` 路由。

## 8. 口述版结论

> MyBatis-Plus 生成的是面向逻辑表的 SQL，ShardingSphere 在 JDBC 层拦截 SQL 并根据分片键选择数据库和实际表。当前有八张分片表，每张逻辑表对应四个实际节点；七张广播表在每个库各有一份完整副本，写操作需要同步到所有数据源。缺少分片键会全路由，但全路由不是广播表。当前没有绑定表，广播表配置的 YAML 列表形式和跨库事务边界还需要重点验证。
