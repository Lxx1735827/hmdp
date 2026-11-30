# 广播表验证手册

> 验证对象：`tb_shop_type`
>
> 验证目标：证明通过 ShardingSphere 执行的写操作会同时到达 `hmdp_0` 和 `hmdp_1`。

## 1. 广播表是什么

广播表是在每个数据源中都保留一份完整物理表的小表。

以 `tb_shop_type` 为例：

```text
hmdp_0.tb_shop_type
hmdp_1.tb_shop_type
```

两个库中的表结构和数据应保持一致。ShardingSphere 对广播表的写操作会发送到所有数据源，读操作通常选择一个数据源。

广播表适合：

- 店铺分类、字典、配置等公共数据。
- 数据量较小、变更频率较低。
- 多个分片都需要读取，或者需要和分片表做本地关联。

广播表不适合：

- 订单、用户、日志等持续增长的数据。
- 不同数据源故意保存不同内容的数据。
- 无法保证所有数据源写操作成功的强一致业务。

## 2. 三种行为不要混淆

| 行为 | 触发原因 | 结果 |
|---|---|---|
| 单分片路由 | 查询包含分片键 | 只访问一个实际节点 |
| 全路由 | 分片表查询缺少分片键 | 访问同一逻辑表的所有实际节点 |
| 广播 | 逻辑表被声明为广播表 | 读通常选一个库，写发送到所有库 |

`tb_user WHERE phone = ?` 是全路由，因为四个 `tb_user_*` 保存不同的用户。

`tb_shop_type WHERE id = ?` 是广播表读取，因为两个数据库都有一份完整的 `tb_shop_type`。

## 3. 验证前检查配置

当前配置：

```yaml
broadcastTables:
  - tb_blog,tb_blog_comments,tb_follow,tb_rollback_failure_log,tb_shop,tb_shop_type,tb_sign
```

ShardingSphere 5.3.2 的 `broadcastTables` 应配置为字符串集合。上面的写法在 YAML 中是一个逗号分隔字符串，不应直接假定七张表都已被识别为广播表。

建议先改成：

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

修改配置后重启应用。配置修正本身不等于验证通过，仍需执行下面的写操作和物理库检查。

## 4. 验证前提

1. `hmdp_0` 和 `hmdp_1` 都存在 `tb_shop_type`。
2. 两张表的字段结构一致。
3. 应用数据源使用 `ShardingSphereDriver`。
4. `sql-show: true` 已开启。
5. 测试数据 ID 使用固定值，例如 `900001`。
6. 测试写入必须通过应用的数据源执行，不能直接在 `hmdp_0` 客户端执行。

检查表是否存在：

```sql
SHOW TABLES FROM hmdp_0 LIKE 'tb_shop_type';
SHOW TABLES FROM hmdp_1 LIKE 'tb_shop_type';
```

清理可能残留的测试数据。以下 SQL 必须通过 ShardingSphere 执行：

```sql
DELETE FROM tb_shop_type WHERE id = 900001;
```

也可以分别直连两个物理库，在确认无业务影响的前提下清理残留：

```sql
DELETE FROM hmdp_0.tb_shop_type WHERE id = 900001;
DELETE FROM hmdp_1.tb_shop_type WHERE id = 900001;
```

## 5. 验证一：INSERT 广播

通过应用的 `JdbcTemplate`、临时集成测试或其他使用同一 Spring 数据源的入口执行：

```sql
INSERT INTO tb_shop_type
    (id, name, icon, sort, create_time, update_time)
VALUES
    (900001, '广播表验证', '', 999, NOW(), NOW());
```

预期 ShardingSphere 日志：

```text
Logic SQL: INSERT INTO tb_shop_type ...
Actual SQL: ds_0 ::: INSERT INTO tb_shop_type ...
Actual SQL: ds_1 ::: INSERT INTO tb_shop_type ...
```

关键不是日志出现了两次，而是两个物理库都能查到这条数据。

直连 `hmdp_0` 和 `hmdp_1` 查询：

```sql
SELECT id, name, sort
FROM hmdp_0.tb_shop_type
WHERE id = 900001;

SELECT id, name, sort
FROM hmdp_1.tb_shop_type
WHERE id = 900001;
```

两个查询都必须返回一条记录。

## 6. 验证二：UPDATE 广播

通过 ShardingSphere 执行：

```sql
UPDATE tb_shop_type
SET name = '广播表验证-更新'
WHERE id = 900001;
```

预期出现 `ds_0` 和 `ds_1` 两条 Actual SQL。

直连两个库检查：

```sql
SELECT id, name
FROM hmdp_0.tb_shop_type
WHERE id = 900001;

SELECT id, name
FROM hmdp_1.tb_shop_type
WHERE id = 900001;
```

两个库中的 `name` 都应为 `广播表验证-更新`。

## 7. 验证三：DELETE 广播

通过 ShardingSphere 执行：

```sql
DELETE FROM tb_shop_type
WHERE id = 900001;
```

直连两个库检查：

```sql
SELECT COUNT(*)
FROM hmdp_0.tb_shop_type
WHERE id = 900001;

SELECT COUNT(*)
FROM hmdp_1.tb_shop_type
WHERE id = 900001;
```

两个计数都必须为 `0`。

## 8. 读操作验证

可以通过现有接口触发广播表查询：

```text
GET /shop-type/list
```

对应代码：

- `ShopTypeController.java:25`
- `ShopTypeController.java:27`

逻辑 SQL 类似：

```sql
SELECT *
FROM tb_shop_type
ORDER BY sort ASC
```

预期只看到一条 Actual SQL，例如选择 `ds_0` 或 `ds_1`。广播表读取通常只选择其中一个数据源，因此只看到一条 Actual SQL 属于正常现象。

读接口不能单独证明广播写入成功，必须结合直连两个物理库的结果。

## 9. 预期证据矩阵

| 操作 | ShardingSphere 日志 | `hmdp_0` 直查 | `hmdp_1` 直查 |
|---|---|---|---|
| INSERT | `ds_0`、`ds_1` 各一次 | 有记录 | 有记录 |
| SELECT | 通常选择一个数据源 | 有记录 | 有记录 |
| UPDATE | `ds_0`、`ds_1` 各一次 | 已更新 | 已更新 |
| DELETE | `ds_0`、`ds_1` 各一次 | 无记录 | 无记录 |

## 10. 常见失败现象

### 只有一条 Actual SQL

可能原因：

1. `broadcastTables` 没有正确解析。
2. SQL 使用的是普通分片表或单表。
3. 实际执行入口绕过了 ShardingSphere 数据源。
4. 日志只采集了部分数据源。

### 两个库都有表，但只有一边有数据

说明写入没有按广播规则发送到所有数据源。优先检查广播表配置和执行入口。

### 应用读到了数据，但其中一个库直查没有

读操作可能恰好选中了有数据的数据源，不能据此认为广播成功。广播验证必须以写后直查两个物理库为准。

### INSERT 报错，提示某张表或字段不存在

检查两个物理库的表结构是否一致。广播表要求所有数据源都能执行同一条 SQL。

### 本次测试通过，但另一个广播表不通过

逐表核对 `broadcastTables` 是否包含该表，并检查表名是否拼写一致。特别注意当前逗号分隔列表可能只被解析成一个整体字符串。

## 11. 完成标准

满足以下条件才可以认为广播表行为已实测验证：

1. `tb_shop_type` 的 INSERT、UPDATE、DELETE 均出现两个数据源的 Actual SQL。
2. 每次写操作后直接查询 `hmdp_0` 和 `hmdp_1`，结果符合预期。
3. 测试数据已清理。
4. 保存配置快照、日志关键行和两个物理库的查询结果。
5. 将实际结果填入 `broadcast-evidence-template.md`。

## 12. 口述版结论

> 广播表是每个数据源保存完整副本的公共表。验证时不能只看接口能不能读到数据，也不能只看是否出现两条日志；必须通过 ShardingSphere 执行写入，再绕过 ShardingSphere 分别直连 `hmdp_0` 和 `hmdp_1`，确认两个物理表都发生了相同的插入、更新和删除。
