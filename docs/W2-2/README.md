# W2-2 登录鉴权独立重写

> 对应任务：`W2 / 鉴权与缓存 / W2-2`
>
> 本次范围：登录事务边界、登录 Token 写入、验证码发送限流、验证码原子校验与一次性消费。
>
> 状态更新：2026-12-02。本文区分“已经落地的实现”和“后续目标契约”，不要混用。

## 本次已完成

| 能力 | 当前实现 | 结果 |
|---|---|---|
| 登录事务边界 | `UserServiceImpl.login()` 不再持有数据库事务；新用户由 `IUserRegistrationService.createUserWithPhone()` 的实现类在独立事务中创建 | 已实现 |
| MySQL 与 Redis 顺序 | 用户创建事务先提交，提交成功后才生成 Token 并写 Redis | 已实现 |
| Redis 写入失败 | 不回滚已经提交的 MySQL 用户，转换为 HTTP 503，让用户重新获取验证码后重试 | 已实现 |
| 登录 Token 写入原子性 | `save_login_token.lua` 原子执行 `DEL + HSET + EXPIRE` | 已实现 |
| 验证码发送限流 | 同一手机号 60 秒冷却、每小时最多 5 次；同一 IP 每小时最多 20 次 | 已实现 |
| 验证码安全消费 | 有效期 120 秒、最多错误 5 次；Lua 原子完成比较、失败计数、成功删除 | 已实现 |
| 并发注册兜底 | 捕获唯一键冲突后重新查询用户；`tb_user_phone.phone` 增加唯一索引迁移 SQL | 已实现，需执行 SQL |

发送验证码的限流窗口是固定小时窗口，冷却时间和发送次数都在 `send_login_code.lua` 中原子判断并写入。校验验证码时不会采用“先 GET、再在 Java 中比较、最后 DEL”的写法，而是由 `verify_login_code.lua` 在一次 Redis 脚本执行内完成比较、计数和删除。

## 事务与失败语义

登录主链路：

```text
校验手机号格式
-> Lua 原子校验并消费验证码
-> 按手机号查询用户
-> 不存在时调用独立事务方法创建用户
-> MySQL 事务提交
-> 生成 Token
-> Lua 原子写入 Redis Token 和 TTL
-> 返回 Token
```

关键约定：

1. `UserServiceImpl.login()` 不开启外层数据库事务，避免把 Redis 操作包进数据库长事务。
2. `IUserRegistrationService.createUserWithPhone()` 的实现只负责 MySQL 用户、用户信息、手机号关联的原子创建。
3. MySQL 提交成功但 Redis 写入失败时，已经创建的用户不删除、不回滚，接口返回 HTTP 503。
4. 客户端重试登录时需要重新获取验证码，因为旧验证码在进入用户查询前已经被一次性消费。
5. 并发创建同一手机号时，数据库唯一索引负责最终裁决，应用层捕获 `DuplicateKeyException` 后重新查询。

数据库前置条件：

- `tb_user_phone` 按 `phone` 分片，因此应把每个物理表的手机号索引升级为唯一索引。
- 新库使用更新后的 `sql/hmdp_0.sql` 和 `sql/hmdp_1.sql`。
- 已有库执行 [w2_2_user_phone_unique.sql](../../sql/w2_2_user_phone_unique.sql)。执行前先检查重复手机号。

不能把 `tb_user.phone` 的单表唯一索引当成分片后的全局唯一约束；这个项目真正适合承担同手机号防重的是按 `phone` 分片的 `tb_user_phone`。

## 当前实现与目标契约的差异

[token-contract.md](token-contract.md) 描述的是后续目标契约，不等于当前代码已经全部完成。目前仍有以下差异：

| 项目 | 当前实现 | 目标契约 |
|---|---|---|
| Token 生成 | `UUID.randomUUID().toString(true)`，32 位十六进制 | 32 字节 `SecureRandom` + Base64URL 无填充，43 位 |
| Redis Value | Hash 字段 | `UserDTO` JSON |
| Token TTL | `36000` 分钟，约 25 天 | `1800` 秒，30 分钟滑动过期 |
| 登录 Token 写入 | Lua 原子 `DEL + HSET + EXPIRE` | `SET key value EX 1800` |
| 拦截器续期 | `HGETALL` 后再 `EXPIRE`，尚未原子化 | `GETEX` 或 Lua 原子续期 |
| 登出 | Controller 中仍是 TODO | 删除当前 Token |
| 401 响应 | 只有 HTTP 401，没有统一 JSON 响应体 | HTTP 401 + JSON |
| 公开接口白名单 | `/shop/**`、`/voucher/**`、`/upload/**` 等范围过宽 | 按方法和路径精确放行 |

## 暂缓或未处理

| 问题 | 当前决定 |
|---|---|
| 验证码返回前端、日志打印明文 | 按本次要求暂缓，当前代码仍保留 `Result.ok(code)` 和明文日志 |
| 密码登录与带盐 MD5 | 未处理。HTTPS 只保护传输过程，不能替代密码慢哈希；当前验证码登录也不应把密码当作认证依据 |
| 代理后的真实客户端 IP | 当前使用 `request.getRemoteAddr()`；部署在负载均衡或反向代理后，需要可信代理配置才能得到真实 IP |
| 绝对会话过期、多设备会话、Token 哈希存储 | 属于后续生产化增强，本次未实现 |

## 代码入口与文档索引

| 代码 | 作用 |
|---|---|
| [UserController.java](../../hmdp-core-service/src/main/java/org/javaup/controller/UserController.java) | 接收发送验证码、登录和用户信息请求 |
| [UserServiceImpl.java](../../hmdp-core-service/src/main/java/org/javaup/service/impl/UserServiceImpl.java) | 登录编排、Token 生成和写入 |
| [IUserRegistrationService.java](../../hmdp-core-service/src/main/java/org/javaup/service/IUserRegistrationService.java) | 用户注册服务接口 |
| [UserRegistrationServiceImpl.java](../../hmdp-core-service/src/main/java/org/javaup/service/impl/UserRegistrationServiceImpl.java) | 独立事务创建用户 |
| [ILoginCodeService.java](../../hmdp-core-service/src/main/java/org/javaup/service/ILoginCodeService.java) | 验证码服务接口及结果枚举 |
| [LoginCodeServiceImpl.java](../../hmdp-core-service/src/main/java/org/javaup/service/impl/LoginCodeServiceImpl.java) | 执行验证码 Lua 脚本并映射结果 |
| [send_login_code.lua](../../hmdp-core-service/src/main/resources/lua/send_login_code.lua) | 验证码发送限流、保存和错误次数重置 |
| [verify_login_code.lua](../../hmdp-core-service/src/main/resources/lua/verify_login_code.lua) | 验证码原子比较、失败计数和一次性删除 |
| [save_login_token.lua](../../hmdp-core-service/src/main/resources/lua/save_login_token.lua) | 登录 Token Hash 与 TTL 原子写入 |
| [WebExceptionAdvice.java](../../hmdp-core-service/src/main/java/org/javaup/config/WebExceptionAdvice.java) | 认证依赖不可用时返回 HTTP 503 |

| 文档 | 内容 |
|---|---|
| [access-matrix.md](access-matrix.md) | Controller 路由的访问级别和目标白名单 |
| [token-contract.md](token-contract.md) | 后续目标 Token 契约，不代表当前实现已全部达标 |
| [login-problems-and-mainstream-options.md](login-problems-and-mainstream-options.md) | 当前问题、已完成修复、剩余风险和主流方案 |
| [interview-qa.md](interview-qa.md) | 登录鉴权逻辑总结与面试问答 |

## 验证

已执行：

```powershell
mvn -pl hmdp-core-service -am -DskipTests compile
mvn -pl hmdp-core-service -am -DskipTests=false '-Dtest=LoginCodeServiceTest,WebExceptionAdviceTest,LoginTransactionBoundaryTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
```

结果：编译成功；定向测试 14 项通过，0 失败。
