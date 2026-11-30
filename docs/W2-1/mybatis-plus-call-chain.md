# MyBatis-Plus 调用链走读

> 目标：从 Controller 跟到 JDBC，明确 MyBatis-Plus 和 ShardingSphere 各自负责什么。

## 1. 一句话边界

- MyBatis-Plus：把 Mapper 方法变成逻辑 SQL，并把结果映射回实体。
- ShardingSphere：拿到逻辑 SQL 后决定连接哪个数据源、访问哪张物理表。
- MySQL：只看到某个具体库里的具体物理表。

## 2. 启动阶段

`application.yml` 配置：

```yaml
spring:
  datasource:
    driver-class-name: org.apache.shardingsphere.driver.ShardingSphereDriver
    url: jdbc:shardingsphere:classpath:shardingsphere.yaml
```

Spring Boot 创建数据源后，MyBatis 的 `SqlSessionFactory` 使用这个数据源。应用中的 Mapper 方法最终通过 `PreparedStatement` 执行，而返回的 JDBC 对象来自 ShardingSphere。

因此，ShardingSphere 的入口不是：

```text
UserServiceImpl
```

而是：

```text
JDBC Connection / PreparedStatement
```

## 3. 通用调用链

```text
HTTP 请求
  -> XxxController
  -> IXxxService
  -> ServiceImpl<Mapper, Entity>
  -> BaseMapper 通用方法
  -> Mapper Proxy
  -> SqlSession
  -> Executor
  -> PreparedStatementHandler
  -> ShardingSpherePreparedStatement
  -> ShardingSphere SQL 解析与路由
  -> ds_0 / ds_1
  -> MySQL 实际表
```

几个容易混淆的位置：

1. `ServiceImpl` 已经封装了 `baseMapper`，业务代码通常不需要手动注入 Mapper。
2. `UserMapper` 没有声明 `getById`，该方法来自 `BaseMapper`。
3. `@TableName("tb_user")` 只声明逻辑表名，不声明物理分片后缀。
4. MyBatis 控制台打印的 SQL 仍然是逻辑 SQL；ShardingSphere 的 `Actual SQL` 才是物理 SQL。

## 4. 真实调用链一：登录时按手机号查用户

入口：

```text
POST /user/login
```

调用路径：

```text
UserController.login
  -> UserServiceImpl.login
  -> userPhoneService.lambdaQuery()
       .eq(UserPhone::getPhone, phone)
       .one()
  -> UserPhoneMapper.selectOne
  -> ShardingSphere 按 phone 路由
```

对应代码：

- `UserController.java:55`
- `UserServiceImpl.java:91`
- `UserServiceImpl.java:107`

逻辑 SQL 类似：

```sql
SELECT *
FROM tb_user_phone
WHERE phone = ?
```

因为 `tb_user_phone` 的分片键就是 `phone`，该查询能够路由到一个实际节点。

紧接着，代码在 `UserServiceImpl.java:115` 执行：

```sql
SELECT *
FROM tb_user
WHERE phone = ?
```

`tb_user` 的分片键是 `id`，当前条件没有 `id`，所以会扫描四个实际表：

```text
ds_0.tb_user_0
ds_0.tb_user_1
ds_1.tb_user_0
ds_1.tb_user_1
```

这是一次全路由。它和广播表的不同点在于：四张用户表保存的是不同用户，不是完整副本。

更直接的做法是先通过 `tb_user_phone` 获取 `user_id`，再按 `tb_user.id = user_id` 查询。

## 5. 真实调用链二：新用户注册

入口仍然在 `UserServiceImpl.login`。当手机号未绑定时，调用：

```text
UserServiceImpl.createUserWithPhone
```

对应代码：`UserServiceImpl.java:204`。

执行顺序：

```text
Snowflake 生成 user.id
  -> save(user)
  -> userInfoService.save(userInfo)
  -> userPhoneService.save(userPhone)
```

映射到 Mapper：

```text
UserServiceImpl.save
  -> UserMapper.insert

UserInfoServiceImpl.save
  -> UserInfoMapper.insert

UserPhoneServiceImpl.save
  -> UserPhoneMapper.insert
```

三张表的实际路由分别是：

| 写入对象 | 逻辑 SQL 目标 | 路由依据 |
|---|---|---|
| `User` | `tb_user` | `id` |
| `UserInfo` | `tb_user_info` | `user_id` |
| `UserPhone` | `tb_user_phone` | `phone` |

前两张表使用相同的用户维度，通常会进入相同数据库；手机号表按哈希路由，可能进入另一个数据库。

方法上有 `@Transactional(rollbackFor = Exception.class)`，但当前没有声明 XA 等跨库事务模式，因此不能仅凭该注解认定三个物理库表具备全局原子性。这是后续一致性分析需要继续确认的点。

## 6. 真实调用链三：按主键查询用户

入口：

```text
GET /user/{id}
```

调用路径：

```text
UserController.queryUserById
  -> userService.getById(userId)
  -> ServiceImpl.getById
  -> BaseMapper.selectById
  -> UserMapper 代理生成 SELECT
  -> ShardingSphere 按 id 路由
```

对应代码：

- `UserController.java:104`
- `UserMapper.java:11`
- `UserServiceImpl.java:53`

逻辑 SQL 和预期实际 SQL：

```text
Logic SQL:
SELECT ... FROM tb_user WHERE id = ? AND deleted = 0

Actual SQL:
SELECT ... FROM tb_user_0 WHERE id = ? AND deleted = 0
```

`ds_0` 还是 `ds_1`、`tb_user_0` 还是 `tb_user_1`，由 `id` 计算。

## 7. 真实调用链四：用户详情主键误用

`UserController.info` 调用：

```java
userInfoService.getById(Long.parseLong(userId))
```

对应代码：`UserController.java:78`。

这里查询的是 `tb_user_info`，但该表分片键是 `user_id`。`getById` 生成的条件是物理主键 `id`，不是 `user_id`，因此会全路由。

项目内已经提供了正确用法：

```java
lambdaQuery()
    .eq(UserInfo::getUserId, userId)
    .one()
```

对应代码：`UserInfoServiceImpl.java:43`。

这个例子适合用来区分：

- 表有主键。
- 表有业务分片键。
- 两者不一定相同。

## 8. 日志观察点

MyBatis-Plus 已开启控制台 SQL：

```yaml
mybatis-plus:
  configuration:
    log-impl: org.apache.ibatis.logging.stdout.StdOutImpl
```

ShardingSphere 已开启 SQL 展示：

```yaml
props:
  sql-show: true
```

观察时按以下顺序判断：

| 观察点 | 看到的内容 | 说明 |
|---|---|---|
| Mapper 日志 | `==> Preparing: SELECT ... FROM tb_user` | MyBatis-Plus 生成逻辑 SQL |
| ShardingSphere | `Logic SQL: SELECT ... FROM tb_user` | ShardingSphere 接收到的仍是逻辑 SQL |
| ShardingSphere | `Actual SQL: ds_0 ::: SELECT ... FROM tb_user_0` | 路由和改写后的物理 SQL |
| MySQL | 执行 `tb_user_0` | 最终只访问具体物理表 |

如果只看到 Mapper 的 Preparing 日志，没有看到 Actual SQL，先检查 `sql-show`、日志级别和应用是否真的使用了 ShardingSphere 数据源。

## 9. 建议的调试走读顺序

1. 在 Controller 方法打断点，确认请求入口和参数。
2. 在 `UserServiceImpl` 业务方法打断点，确认查询顺序。
3. 在 `ServiceImpl.getById` 或 `BaseMapper` 调用处继续跟进。
4. 在 MyBatis Mapper Proxy 处确认最终调用的是哪个 `MappedStatement`。
5. 在 JDBC `PreparedStatement` 执行处确认连接来自 ShardingSphere。
6. 对照控制台中的 Logic SQL、Actual SQL 和物理库数据。

不建议只停在 Mapper 接口的源码上。真正发生分片的位置在 JDBC 执行阶段，Mapper 接口本身通常看不到任何数据库连接或路由代码。

## 10. 口述版结论

> MyBatis-Plus 的 `ServiceImpl` 和 `BaseMapper` 只负责把业务方法转换成逻辑 SQL。SQL 经过 MyBatis 的代理、SqlSession 和 Executor 后进入 JDBC，ShardingSphere 驱动在此期间根据分片键完成路由和物理表改写。项目里 `id` 查询可以单分片命中，按手机号查 `tb_user` 或按主键查 `tb_user_info` 则会全路由，这些都是由分片键选择造成的。
