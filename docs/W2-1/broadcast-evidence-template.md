# 广播表验证证据

> 验证对象：`tb_shop_type`
>
> 测试 ID：`900001`

## 1. 环境信息

| 项目 | 内容 |
|---|---|
| 验证日期 | 待填写 |
| 应用版本/Commit | 待填写 |
| ShardingSphere 版本 | `5.3.2` |
| 配置修正 | 待填写，例如“已拆分 broadcastTables” |
| 启动日志位置 | 待填写 |

## 2. 配置快照

```yaml
# 粘贴验证时实际使用的 broadcastTables 配置
```

## 3. INSERT 证据

### 执行 SQL

```sql
INSERT INTO tb_shop_type
    (id, name, icon, sort, create_time, update_time)
VALUES
    (900001, '广播表验证', '', 999, NOW(), NOW());
```

### Logic SQL / Actual SQL

```text
# 粘贴实际日志
```

### 物理库直查

```sql
SELECT id, name, sort FROM hmdp_0.tb_shop_type WHERE id = 900001;
SELECT id, name, sort FROM hmdp_1.tb_shop_type WHERE id = 900001;
```

```text
hmdp_0:
待填写

hmdp_1:
待填写
```

## 4. UPDATE 证据

### 执行 SQL

```sql
UPDATE tb_shop_type
SET name = '广播表验证-更新'
WHERE id = 900001;
```

### Logic SQL / Actual SQL

```text
# 粘贴实际日志
```

### 物理库直查

```sql
SELECT id, name FROM hmdp_0.tb_shop_type WHERE id = 900001;
SELECT id, name FROM hmdp_1.tb_shop_type WHERE id = 900001;
```

```text
hmdp_0:
待填写

hmdp_1:
待填写
```

## 5. DELETE 证据

### 执行 SQL

```sql
DELETE FROM tb_shop_type
WHERE id = 900001;
```

### Logic SQL / Actual SQL

```text
# 粘贴实际日志
```

### 物理库直查

```sql
SELECT COUNT(*) FROM hmdp_0.tb_shop_type WHERE id = 900001;
SELECT COUNT(*) FROM hmdp_1.tb_shop_type WHERE id = 900001;
```

```text
hmdp_0:
待填写

hmdp_1:
待填写
```

## 6. 结论

| 检查项 | 结果 | 备注 |
|---|---|---|
| INSERT 到达两个数据源 | 待填写 | |
| UPDATE 到达两个数据源 | 待填写 | |
| DELETE 到达两个数据源 | 待填写 | |
| 两个物理库数据一致 | 待填写 | |
| 测试数据已清理 | 待填写 | |

最终结论：

```text
待填写
```
