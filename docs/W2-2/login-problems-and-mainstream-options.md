# 登录问题审计与主流方案

> 审计对象：HMDP-Plus 当前 W2-2 登录链路。  
> 目标：记录原问题、本次已经完成的修复、仍需处理的风险，并对照业界常见登录与会话方案。  
> 状态更新：2026-12-02。结论面向 W2-2 任务验收和面试表达。

## 1. 结论先说

本次已经修复了最关键的登录一致性、Token 写入原子性和验证码消费安全问题：

1. `login()` 不再持有数据库长事务，新用户由独立事务服务创建；MySQL 提交成功后才写 Redis Token。
2. MySQL 提交成功但 Redis 写入失败时，不回滚用户，返回 HTTP 503，让用户重新获取验证码后重试。
3. 登录 Token 写入改为 Lua 原子执行 `DEL + HSET + EXPIRE`，不会再出现“Hash 已写入但没有 TTL”。
4. 验证码发送增加手机号冷却、手机号小时上限和 IP 小时上限；验证码 120 秒有效，最多错误 5 次。
5. 验证码校验改为 Lua 原子比较、计数和删除，成功一次后立即失效，避免并发重放。

当前仍需区分清楚：

- 拦截器续期仍是 `HGETALL` 后再 `EXPIRE`，尚未原子化。
- Token 生成、Redis Value 和 TTL 仍与目标契约不一致。
- 登出、统一 401 JSON 和精确白名单尚未实现。
- 验证码返回前端和日志打印明文按本次要求暂缓。
- 密码登录和带盐 MD5 未处理。

当前项目最合适的主线仍然是：

```text
手机号验证码认证
-> MySQL 保存用户
-> 数据库事务提交
-> Redis 保存不透明 Token
-> 拦截器读取并续期 Token
-> 登出时删除服务端会话
```

不建议因为“面试看起来高级”就立刻改成 JWT、OAuth2 或 Passkey。更合理的入围路线是：

```text
本次已修数据一致性和验证码消费安全
-> 继续修拦截器续期原子性
-> 补齐 Token 契约、登出、错误码和接口白名单
-> 增加滑动过期 + 绝对过期、多设备会话、审计日志
-> 再考虑 MFA、Passkey、OIDC/OAuth2
```

## 2. 当前登录链路

### 2.1 正常登录

```text
POST /user/login
-> RefreshTokenInterceptor
-> LoginInterceptor（/user/login 被排除）
-> UserController.login
-> UserServiceImpl.login
-> ILoginCodeService.verifyCode
-> verify_login_code.lua 原子校验并删除验证码
-> 查询 MySQL 用户
-> 新用户时调用 IUserRegistrationService 独立事务创建
-> MySQL 事务提交
-> 生成 Token
-> save_login_token.lua 原子保存 Token 和 TTL
-> 返回 Token
```

关键代码位置：

- 拦截器注册：`MvcConfig.java`
- Token 刷新：`RefreshTokenInterceptor.java`
- 登录入口：`UserController.java`
- 登录编排：`UserServiceImpl.java`
- 独立注册事务接口：`IUserRegistrationService.java`
- 独立注册事务实现：`UserRegistrationServiceImpl.java`
- 验证码脚本编排接口：`ILoginCodeService.java`
- 验证码脚本编排实现：`LoginCodeServiceImpl.java`
- Redis 常量：`RedisConstants.java`

### 2.2 关于“写 MySQL 和写 Redis”

不是每次登录都会写 MySQL：

- 已有用户登录：读取 MySQL，然后写 Redis 会话。
- 新用户登录或注册：先写 MySQL 用户，再写 Redis 会话。

真正需要关注的是新用户创建这条链路。原实现中 `login()` 带有事务，MySQL 写入后事务尚未提交，就往 Redis 写了 Token；如果后续数据库操作回滚，会留下指向不存在用户的 Token。

本次已把注册拆到独立事务服务中。`UserServiceImpl.login()` 本身没有 `@Transactional`，`IUserRegistrationService` 的代理方法返回前完成提交，返回后才生成 Token 和写 Redis。

正确表述不是简单的“先写 MySQL 再写 Redis”，而是：

```text
MySQL 事务成功提交之后，再签发 Redis Token
```

## 3. 问题状态

| 编号 | 级别 | 问题 | 当前状态 |
| --- | --- | --- | --- |
| P0-1 | P0 | MySQL 事务提交前写 Redis Token | 已修复 |
| P0-2 | P0 | Redis 写入与续期非原子 | 部分修复：登录写入已原子化，拦截器续期未处理 |
| P0-3 | P0 | 验证码不限流、不限次数、不一次性消费 | 核心已修复 |
| P0-3a | P0 | 验证码响应和日志打印明文 | 按用户要求暂缓 |
| P0-4 | P0 | 密码使用带盐 MD5 | 未处理 |
| P1-1 | P1 | Token 生成、Value、TTL 与目标契约不一致 | 未处理 |
| P1-2 | P1 | 登出接口仍是 TODO | 未处理 |
| P1-3 | P1 | 未登录没有统一 JSON | 未处理 |
| P1-4 | P1 | 公开接口白名单过宽 | 未处理 |
| P1-5 | P1 | 前端密码与后端验证码契约不一致 | 未处理 |
| P1-6 | P1 | 并发注册可能创建同一手机号用户 | 已增加唯一索引迁移，应用层已处理冲突重查 |
| P2-1 | P2 | 登录签发 Redis 故障语义不明确 | 已返回 HTTP 503 |
| P2-2 | P2 | 只有滑动过期，没有绝对过期 | 未处理 |
| P2-3 | P2 | 没有多设备会话索引 | 未处理 |
| P2-4 | P2 | Redis 中存原始 Token 作为 Key | 未处理 |
| P2-5 | P2 | 没有登录审计和风险告警 | 未处理 |
| P2-6 | P2 | 没有 MFA、Passkey、OIDC | 未处理 |

## 4. P0 问题与解决方案

### 4.1 P0-1：MySQL 事务未提交就写 Redis（已修复）

#### 原实现风险

原实现的事务执行顺序类似：

```text
开启事务
-> 插入用户
-> 写 Redis Token
-> 提交事务
```

如果最后提交失败，或者事务中的其他数据库操作回滚：

```text
MySQL 用户不存在
Redis Token 仍然存在
```

后续请求携带这个 Token 时，Token 看起来有效，但关联用户可能不存在或数据不完整。

#### 正确方案

把“用户持久化”和“会话签发”拆成两个阶段：

```text
阶段一：事务内完成用户查询或创建，并提交事务
阶段二：事务提交成功后生成 Token，写入 Redis
```

示意流程：

```text
findOrCreateUser(phone)
-> MySQL 事务提交
-> generateSecureToken()
-> SET login:token:{token} UserDTO JSON EX 1800
-> 返回 Token
```

不要让外层登录编排方法包住一个长事务，再在事务中执行 Redis。只让真正需要数据库原子性的用户查询/创建进入事务。

本次实现：

1. 删除 `UserServiceImpl.login()` 上的 `@Transactional`。
2. 新增 `IUserRegistrationService.createUserWithPhone()` 及其实现，只包住用户、用户信息和手机号关联的数据库写入。
3. 登录编排调用注册服务，代理事务提交完成后才生成 Token。
4. `saveLoginToken()` 使用 Lua 原子写入 Redis，失败转换为 `AuthenticationServiceUnavailableException`。
5. `WebExceptionAdvice` 将认证基础设施异常映射为 HTTP 503。

#### 为什么不用分布式事务

MySQL 是用户数据的权威来源，Redis 是派生出来的会话状态，不需要为了一个登录请求引入分布式事务。

如果 MySQL 已提交但 Redis 写入失败：

- 不建议回滚 MySQL 用户创建。
- 不返回可用 Token。
- 返回登录失败或服务暂不可用。
- 用户重新获取验证码后重试登录即可。新用户已经存在，下一次按已有用户处理。

这比“数据库回滚但 Redis 会话残留”安全得多。

#### 并发注册补充

“先查手机号，再插入用户”不能抵御并发注册。本次采用的兜底是：

1. `tb_user_phone` 按 `phone` 分片，因此在同一物理表内为 `phone` 建立唯一索引。
2. 注册事务插入用户信息，唯一键冲突时整个注册事务回滚。
3. `UserServiceImpl` 捕获 `DuplicateKeyException` 后重新查询已提交用户。

已有数据库需要执行 [w2_2_user_phone_unique.sql](../../sql/w2_2_user_phone_unique.sql)。不能把 `tb_user.phone` 的单表唯一索引当成 ShardingSphere 下的全局唯一约束，因为 `tb_user` 是按用户 ID 分片的。

### 4.2 P0-2：Redis 写入与续期非原子（部分修复）

#### 已完成：登录 Token 写入原子化

原写入逻辑是先 `HSET`，再 `EXPIRE`。两次调用之间如果失败，就会出现：

```text
Token 数据已写入
TTL 没有设置
```

本次新增 `save_login_token.lua`，在一个脚本内执行：

```lua
DEL tokenKey
HSET tokenKey field value ...
EXPIRE tokenKey ttl
```

这样登录签发阶段不会留下“有数据但没有 TTL”的 Token Hash。脚本返回值或 Redis 访问异常会转换为 HTTP 503。

#### 尚未处理：拦截器续期

`RefreshTokenInterceptor` 仍然先执行 `HGETALL`，再执行 `EXPIRE`，读取和续期不是一个原子操作。因此当前只能确认“登录写入已原子化”，不能声称“整个 Token 生命周期都已原子化”。

后续推荐实现：

如果 Redis 版本支持 `GETEX`：

```text
写入会话：
SET login:token:{token} <UserDTO JSON> EX 1800

读取并续期：
GETEX login:token:{token} EX 1800

登出：
DEL login:token:{token}
```

如果 Redis 版本较旧，使用 Lua 脚本把 `GET` 和 `EXPIRE` 合并为一个原子操作。

#### 兼容当前 Hash 结构

如果暂不迁移 Hash 结构，续期也应使用 Lua 保证：

```text
HSET + EXPIRE
HGETALL + EXPIRE
```

每组命令各自原子执行。更推荐直接迁移为 JSON String，读写更简单，也更符合 W2-2 的目标 Token 契约。

#### 滑动过期不等于永久有效

每次访问都续期只能解决“活跃用户中途掉线”的问题。还需要绝对有效期，例如：

```text
空闲超时：30 分钟
绝对超时：8 小时
```

即使攻击者持续使用被盗 Token，到达绝对超时后也必须重新认证。

### 4.3 P0-3：验证码安全不足（核心已修复）

#### 已完成：发送限流

`send_login_code.lua` 在一个原子脚本内依次检查并写入：

| 维度 | Key | 限制 |
| --- | --- | --- |
| 手机号冷却 | `login:code:cooldown:{phone}` | 60 秒内只能发送一次 |
| 手机号小时窗口 | `login:code:send:phone:{phone}` | 每小时最多 5 次 |
| IP 小时窗口 | `login:code:send:ip:{ip}` | 每小时最多 20 次 |
| 验证码 | `login:code:{phone}` | TTL 120 秒 |
| 错误次数 | `login:code:attempt:{phone}` | 发送新验证码时重置 |

检查顺序是冷却、手机号上限、IP 上限。任一项拒绝时不会写入新验证码，也不会增加其他维度的计数。

#### 已完成：原子校验与一次性消费

`verify_login_code.lua` 在一个脚本内完成：

```text
读取验证码
-> 若不存在，返回过期
-> 若错误次数已达 5 次，删除验证码并拒绝
-> 验证码错误时原子递增尝试次数
-> 第 5 次错误时删除验证码
-> 验证码正确时同时删除验证码和尝试次数
```

这样不会出现两个并发登录请求都先读到同一个验证码、再各自删除的情况。比较、计数和删除被放在同一个 Redis 原子执行单元内。

#### 仍暂缓：验证码明文

按本次要求，以下两项暂不修改：

- `/user/code` 仍使用 `Result.ok(code)` 返回验证码。
- 发送验证码日志仍打印明文。

因此当前实现适合学习和联调，不能直接视为生产级短信登录。生产环境必须通过短信服务发送，并确保响应、日志、监控标签中都不出现验证码。

#### IP 限流的边界

当前使用 `request.getRemoteAddr()` 获取客户端地址。部署在 Nginx、网关或负载均衡之后时，这个值可能是代理地址。生产环境需要只信任明确配置的代理，并从可信转发头中解析真实 IP；不能无条件相信客户端自己填写的 `X-Forwarded-For`。

### 4.4 P0-4：密码存储方案不可用于正式密码登录

当前密码编码使用带盐 MD5。加盐只能阻止相同密码直接产生相同摘要，不能弥补 MD5 速度过快的问题。

HTTPS 解决的是“密码在客户端到服务端传输过程中不被窃听或篡改”，不解决“数据库泄露后攻击者能否快速还原密码”。服务端仍必须使用 Argon2id、bcrypt、scrypt 或 PBKDF2 等慢哈希，并为每个密码使用独立随机盐。HTTPS 和密码存储是两层不同的防线，不能互相替代。

如果只是验证码登录，密码字段不是认证依据，应该先修正前后端契约。如果以后确实要支持密码登录：

- 密码必须是慢哈希。
- 每个密码使用独立随机盐。
- 推荐 Argon2id。
- 可使用 bcrypt、scrypt 或 PBKDF2。
- 不要使用 MD5、SHA-1、SHA-256 直接存密码。

OWASP 当前建议示例：

| 算法 | 最低参考配置 |
| --- | --- |
| Argon2id | `m=19456 KiB, t=2, p=1` |
| bcrypt | work factor 至少 10，输入最多 72 bytes |
| PBKDF2-HMAC-SHA256 | 600000 次迭代 |

还应注意：

- 密码错误和账号不存在的响应应保持一致。
- 登录接口必须限流。
- 高价值账号应要求 MFA。
- 密码重置流程本身也必须防枚举、限流和令牌重放。

## 5. P1 问题与解决方案

### 5.1 Token 契约不一致

当前实现与 W2-2 目标契约存在差异：

| 项目 | 当前实现 | W2-2 建议目标 | 状态 |
| --- | --- | --- | --- |
| Token 生成 | `UUID.randomUUID().toString(true)` | 32 字节 `SecureRandom` + Base64URL 无填充 | 未迁移 |
| Token 长度 | 32 位十六进制字符串 | 43 位 Base64URL 字符串 | 未迁移 |
| 请求头 | `authorization` | 统一为 `authorization`，不带 `Bearer` | 已一致 |
| Redis Key | `login:token:{token}` | `login:token:{token}` | 已一致 |
| Redis Value | Hash | `UserDTO` JSON | 未迁移 |
| 登录写入 | Lua 原子 `DEL + HSET + EXPIRE` | `SET` JSON + TTL | 原子性已修复，格式未迁移 |
| TTL | `36000` 分钟，约 25 天 | `1800` 秒，滑动过期 | 未迁移 |
| 续期 | `HGETALL` 后 `EXPIRE` | `GETEX` 或 Lua 原子续期 | 未处理 |
| 登出 | TODO | `DEL` 当前 Token | 未处理 |
| 未登录 | 仅 HTTP 401 | HTTP 401 + 统一 JSON | 未处理 |

建议把 Token 契约固定为：

```text
Token 类型：随机不透明 Token
生成方式：32 字节 SecureRandom，Base64URL 无填充
Token 长度：43 位
请求头：authorization: <token>
Redis Key：login:token:{token}
Redis Value：UserDTO JSON
TTL：1800 秒
过期模式：滑动过期
登出：DEL login:token:{token}
```

不透明 Token 的核心优势是：

- 服务端是会话状态的权威来源。
- 撤销简单，删除 Redis Key 即可。
- 可以随时调整 TTL、设备策略和风险策略。
- 不需要把用户信息暴露在可解码的 JWT payload 中。

### 5.2 登出必须是服务端失效

只删除前端保存的 Token 不够。攻击者如果已经拿到 Token，仍然可以继续访问。

推荐流程：

```text
读取 authorization
-> 校验 Token 格式
-> DEL login:token:{token}
-> 清理用户 ThreadLocal
-> 返回成功
```

如果使用 JWT，JWT 本身无法直接删除，因此还需要短 TTL、撤销列表、Token Status List 或 Refresh Token 轮换机制。这也是当前单体项目使用 Redis 不透明 Token 更简单的原因。

### 5.3 401、403、503 要分开

推荐语义：

| 场景 | HTTP 状态 | 响应 |
| --- | --- | --- |
| 受保护接口没有 Token | 401 | 未登录或登录已过期 |
| Token 无效或已过期 | 401 | 未登录或登录已过期 |
| 用户已认证但权限不足 | 403 | 无权限访问 |
| Redis 不可用，无法校验受保护接口 | 503 | 认证服务暂不可用 |
| 公开接口携带无效 Token | 匿名访问或忽略无效 Token | 不阻断公开接口 |
| 验证码发送过于频繁 | 429 | 请求过于频繁 |
| 验证码错误或过期 | 400 或 401 | 通用登录失败信息 |

未登录响应建议统一为：

```json
{
  "success": false,
  "errorMsg": "未登录或登录已过期"
}
```

不要在响应中说明“Token 在 Redis 中不存在”“用户被锁定”等内部细节。

### 5.4 公开接口白名单必须精确

当前使用 `/shop/**`、`/voucher/**`、`/upload/**` 这种大范围排除，容易让新增接口意外变成匿名可访问。

更稳妥的白名单策略：

- 按 HTTP 方法 + 路径精确放行。
- 只放行确实需要匿名的接口。
- 公开接口上的无效 Token 按匿名访问处理。
- 公开接口上的有效 Token 仍应尽量加载用户身份。
- 新增接口默认受保护，而不是默认公开。
- 使用测试固定白名单行为。

例如不要直接放行全部店铺接口，而应只允许：

```text
GET /shop/{id}
GET /shop/of/type
```

具体路径仍需结合项目和接口访问矩阵确认。

### 5.5 并发注册依赖唯一索引

应用层的“查询手机号是否已存在”只是快速路径，不是并发安全保证。

本次流程：

```text
查询已存在用户
-> 不存在时执行独立注册事务
-> tb_user_phone.phone 唯一索引裁决并发
-> DuplicateKeyException 时重新查询已提交用户
```

前提是数据库手机号字段存在唯一约束。当前项目不能只依赖 `tb_user.phone`，因为该表按用户 ID 分片，单表唯一并不等于全局唯一；更适合作为兜底的是按 `phone` 分片的 `tb_user_phone`。已有库需要执行本次新增的迁移 SQL。

### 5.6 前端和后端登录契约要一致

当前前端提交手机号 + 密码，但后端实际只校验验证码。这会导致：

- 用户误以为密码参与了认证。
- 修改密码不会影响登录安全性。
- 未来增加密码校验时容易破坏前端契约。
- 面试时无法清楚说明到底采用哪种认证因子。

选择一种明确方案：

1. 继续验证码登录：前端移除密码输入，密码字段不参与认证。
2. 改为密码登录：实现密码校验、慢哈希、限流、错误处理和密码重置。
3. 同时支持：明确登录方式、优先级、失败回退和风控规则，不要让验证码失败后静默降级到弱认证。

## 6. P2 问题与生产增强

### 6.1 Redis 故障语义

需要区分：

- Token 不存在：认证失败，返回 401。
- Redis 连接失败或超时：认证服务不可用，返回 503。

不能把 Redis 故障误报成“用户未登录”，否则会导致全站用户被登出，也无法通过监控区分业务失败和基础设施故障。

### 6.2 Redis 中存储 Token 哈希

当前 Redis Key 直接包含原始 Token。如果 Redis 只读数据泄露，攻击者可以直接使用这些 Token。

增强方案：

```text
客户端持有原始 Token
服务端保存 SHA-256(Token) 作为 Key
请求时服务端计算哈希后查 Redis
```

这样 Redis 泄露不会直接得到可用凭据。是否实施取决于威胁模型，但这是面试中很有价值的加分点。

### 6.3 多设备会话与远程下线

建议增加用户会话索引：

```text
login:user:{userId}:sessions
```

记录：

- Token 哈希
- 创建时间
- 最后访问时间
- 设备标识
- User-Agent 摘要
- 登录 IP 的风险标签
- 会话状态

这样可以支持：

- 查看当前在线设备。
- 注销单个设备。
- 退出所有设备。
- 修改密码后强制失效全部会话。
- 检测异常登录。

IP 和 User-Agent 只能作为风险信号，不能单独作为认证因素，因为它们可以被伪造或变化。

### 6.4 登录审计与告警

至少记录：

- 登录成功和失败。
- 验证码发送和验证失败次数。
- Token 创建、刷新、注销。
- 登录设备、时间、IP 风险标签。
- 密码或验证码错误次数超限。
- 账号被禁用或强制下线。

日志中不得记录：

- 验证码明文。
- 完整 Token。
- 密码。
- 完整身份证、手机号等敏感个人数据。

### 6.5 前端存储与 CSRF、XSS 边界

如果 Token 放在 `localStorage`：

- 任何 XSS 都能读取。
- 不自动随请求发送，CSRF 风险相对较低。
- 必须严格做 XSS 防护和依赖治理。

如果 Token 改为 Cookie：

- 应设置 `HttpOnly`。
- HTTPS 环境设置 `Secure`。
- 设置合理的 `SameSite`。
- 必须补充 CSRF Token 和状态修改接口保护。
- 登录表单本身也要考虑 Login CSRF。

不存在“存哪里绝对安全”的答案，需要结合前端架构、威胁模型和 CSRF/XSS 防护能力。

## 7. 推荐目标流程

以下流程是后续目标状态，不代表当前代码已经全部完成。当前登录 Token 仍使用 Hash、UUID 和约 25 天 TTL，拦截器续期也尚未原子化。

### 7.1 发送验证码

```text
请求手机号
-> 校验手机号格式
-> 手机号、IP、设备维度限流
-> 生成一次性验证码
-> Redis SET EX 120
-> 通过短信服务发送
-> 返回统一结果，不返回验证码明文
```

### 7.2 登录

```text
请求手机号 + 验证码
-> 校验验证码格式和尝试次数
-> 原子比较并删除验证码
-> 查询用户
-> 新用户时在独立事务中创建
-> 等待 MySQL 事务提交
-> SecureRandom 生成 Token
-> SET login:token:{token} UserDTO JSON EX 1800
-> 返回 Token
```

### 7.3 访问受保护接口

```text
读取 authorization
-> 校验 Token 格式
-> GETEX login:token:{token} EX 1800
-> 反序列化 UserDTO
-> 写入 ThreadLocal
-> 放行
```

如果没有用户：

```text
受保护接口 -> 401
公开接口 -> 按匿名访问继续
Redis 故障 -> 受保护接口 503
```

请求结束后必须清理 ThreadLocal，防止线程池复用导致用户身份串线。

### 7.4 登出

```text
读取 authorization
-> 校验 Token
-> DEL login:token:{token}
-> 可选：删除用户会话索引
-> 清理 ThreadLocal
-> 返回成功
```

## 8. 主流登录方案对比

“完善的登录方案”不是单一框架，而是认证方式、会话模型和安全控制组合。常见的方案可以分成以下几类。

### 8.1 服务端不透明 Token + Redis

适合：

- 单体应用。
- 中小型业务。
- 需要强撤销能力。
- 希望控制实现复杂度。

优点：

- 服务端可以立即让 Token 失效。
- 容易实现滑动过期和绝对过期。
- 容易管理多设备会话。
- Token 不携带可解码的用户信息。

代价：

- 每次请求通常需要查询 Redis。
- Redis 成为关键基础设施。
- 需要处理 Redis 原子性和故障降级。

结论：这是当前 HMDP-Plus 最适合的主线方案。

### 8.2 JWT + Refresh Token Rotation

适合：

- 多服务、跨域 API。
- 资源服务器较多。
- 希望网关或服务本地验签。
- 需要接入标准 OAuth2/OIDC 生态。

常见结构：

```text
短期 Access Token
+ 较长期 Refresh Token
+ Refresh Token 每次使用后轮换
+ 旧 Refresh Token 再次使用触发重放检测
```

优点：

- 验签可以在本地完成。
- 适合分布式服务和标准协议。
- Access Token 可以设置较短有效期。

代价：

- 撤销比服务端会话复杂。
- 需要处理算法允许列表、`iss`、`aud`、`exp` 和密钥轮换。
- 需要 Refresh Token 存储、轮换和重放检测。
- 如果引入撤销列表，实际上又需要服务端状态。
- JWT payload 默认可读，不能放敏感信息。

安全要点：

- 拒绝 `alg=none`。
- 只接受明确允许的签名算法。
- 验证 `iss`、`aud`、`exp`。
- 不信任 Token Header 中任意提供的验证密钥。
- 不把手机号、身份证、权限黑名单等敏感信息直接塞进 payload。
- Access Token 短有效期，Refresh Token 轮换并检测重用。

结论：当前单体项目没必要为了“看起来更高级”而替换 Redis 不透明 Token。

### 8.3 Cookie Session

适合：

- 同域传统 Web 应用。
- 浏览器和服务器共享同一套站点范围。
- 希望浏览器自动携带会话 Cookie。

推荐设置：

- `HttpOnly`
- `Secure`
- `SameSite=Lax` 或更严格策略
- 尽量使用 `__Host-` Cookie 前缀
- 服务端 Session 可存储在 Redis

需要额外重视：

- CSRF。
- 登录 CSRF。
- XSS 下的会话保护。
- 跨子域共享 Cookie 的边界。

结论：当前接口使用 `authorization` Header 时，不必为了 W2-2 强行改成 Cookie。

### 8.4 OAuth 2.0 / OpenID Connect

OAuth 2.0 主要是授权框架，OpenID Connect 在 OAuth 2.0 上提供认证层。

适合：

- 第三方登录。
- 企业 SSO。
- 微服务统一身份平台。
- 不希望自建完整账号和认证系统。

常见安全实践：

- 授权码模式 + PKCE。
- 不使用已废弃的隐式模式。
- 不使用 Resource Owner Password Credentials Grant。
- 校验 `state`、`nonce`、`iss` 和回调地址。
- Refresh Token 使用轮换或发送方约束机制。

代表产品和项目：

- Keycloak：Java 生态常见的开源 IAM，支持 OIDC、SAML 和 SSO。
- Ory Kratos：面向云原生的身份管理系统。
- Casdoor：支持 OAuth、OIDC、SAML、LDAP、MFA 等能力。
- Logto：面向多租户、SSO 和 RBAC 的开源身份平台。
- SuperTokens：可自托管的开源认证平台。
- Spring Authorization Server：Spring 生态的 OAuth2/OIDC 授权服务器。

这些项目的价值主要在于标准协议、SSO、MFA、账号生命周期和审计，不是“引入一个库就自动安全”。

结论：当前项目只有单一应用时，不是 W2-2 的第一步；以后做第三方登录或统一身份平台时再引入。

### 8.5 Passkey / WebAuthn

Passkey 基于 WebAuthn/FIDO2，使用公钥凭据代替共享密码。

核心流程：

```text
服务端生成随机 challenge
-> 浏览器调用 WebAuthn
-> 认证器保存私钥并签名
-> 服务端验证签名、挑战、RP ID 和 Origin
-> 建立登录会话
```

优点：

- 抗钓鱼。
- 不需要向服务器发送共享密码。
- 可以使用设备生物识别或 PIN。
- 可作为无密码登录或 MFA。

落地要求：

- 使用维护良好的 WebAuthn 服务端库。
- challenge 至少 16 字节，短 TTL，一次性使用。
- 严格验证 RP ID 和 Origin。
- 支持多个认证器。
- 设计可靠的账号恢复流程。
- 重要操作前要求重新认证。

结论：不建议当前立刻实现，但非常适合作为面试扩展点。

### 8.6 密码 + MFA

适合：

- 有长期账号体系的业务。
- 需要密码登录或企业账号。
- 高价值账号需要第二认证因素。

密码部分：

- Argon2id、bcrypt、scrypt 或 PBKDF2。
- 独立盐。
- 登录限流。
- 通用错误消息。
- 防撞库和密码喷洒。

MFA 部分：

- TOTP 通常优于短信验证码。
- 短信和 PSTN 属于受限认证器。
- OTP 必须短 TTL、一次性、限制尝试次数、成功即失效。
- 不记录 OTP 明文。
- 必须设计恢复流程，并保护恢复流程本身。

结论：如果项目以后真的需要长期密码账号，优先做密码慢哈希 + TOTP，而不是只把 MD5 换掉。

## 9. 一个“完善登录方案”通常包含什么

可以把登录系统拆成八层：

1. 身份证明：验证码、密码、Passkey、OIDC、企业 SSO。
2. 凭据存储：慢哈希、唯一盐、密钥管理和最小权限。
3. 会话签发：不透明 Token、JWT 或 Cookie Session。
4. 请求认证：拦截器、过滤器或网关验签。
5. 生命周期：滑动过期、绝对过期、刷新、注销、多设备管理。
6. 风险控制：限流、验证码、错误次数、设备风险、异常登录告警。
7. 运维审计：结构化日志、指标、告警、会话查询、登录历史。
8. 恢复能力：找回账号、重置密码、恢复 MFA、吊销被怀疑的会话。

只实现第 1 层和第 3 层，只能算“能登录”；只有把第 5 至第 8 层补齐，才更接近“完善”。

## 10. 当前项目可以加入的点

### 10.1 本次已经落地

1. MySQL 用户事务提交后再写 Redis Token。
2. 登录 Token 写入使用 Lua 原子完成 `DEL + HSET + EXPIRE`。
3. 验证码发送冷却、手机号小时上限和 IP 小时上限。
4. 验证码 120 秒 TTL、最多错误 5 次、成功即删除。
5. 验证码比较、错误计数和删除由 Lua 原子完成。
6. Redis 登录写入失败返回 HTTP 503。
7. 并发注册冲突重查，并提供 `tb_user_phone` 唯一索引迁移。
8. 使用单元测试固定事务边界、Lua 结果映射和 503 异常处理。

### 10.2 W2-2 仍需完成

1. 拦截器续期改为 `GETEX` 或 Lua 原子操作。
2. Token 改为 32 字节 `SecureRandom` + Base64URL。
3. Redis 保存 `UserDTO` JSON，TTL 改为 1800 秒。
4. 未登录返回 HTTP 401 和统一 JSON。
5. 实现服务端登出，删除 Redis Token。
6. 公开接口按方法和路径精确放行。
7. 验证码不返回响应、不打印明文。
8. 用集成测试覆盖真实 Redis、过期、登出、白名单和 Redis 故障。

### 10.3 生产化增强

1. 滑动过期 + 绝对过期。
2. 多设备会话索引和远程注销。
3. Redis 保存 Token 哈希。
4. 受保护接口 Redis 故障返回 503，不误报 401。
5. 登录审计日志和异常告警。
6. 账号禁用后立即失效当前会话。
7. 管理端强制下线。
8. 密码登录时改用 Argon2id 或 bcrypt。
9. 可信代理下的真实客户端 IP 解析。
10. Redis 脚本和数据库唯一约束的集成测试。

### 10.4 面试加分扩展

1. Refresh Token Rotation 和重放检测。
2. MFA + TOTP 恢复流程。
3. Passkey / WebAuthn 抗钓鱼认证。
4. OIDC 第三方登录和统一 SSO。
5. 风险自适应 MFA。
6. DPoP 或 mTLS 发送方约束 Token。
7. JWT Token Status List 和撤销策略。
8. 登录设备指纹、IP 风险评分和异地登录通知。
9. CSRF 与 XSS 的边界分析。
10. 认证系统的容量、Redis 高可用和故障降级设计。

## 11. 验证清单与当前结果

### 11.1 数据一致性

已用单元测试固定：

- `UserServiceImpl.login()` 上没有 `@Transactional`。
- `UserRegistrationServiceImpl.createUserWithPhone()` 上有独立事务注解。
- 登录签发 Redis 故障映射为 HTTP 503。
- 空白验证码在访问 Redis 和数据库前直接失败。

仍需环境级验证：

- 注册事务回滚时数据库无残留用户。
- MySQL 提交成功但 Redis 故障时，用户保留且不返回 Token。
- 并发请求同一手机号时，唯一索引裁决后只保留一个用户。

### 11.2 Token 生命周期

当前实现：

- Token Hash 写入与 TTL 已经由 Lua 原子完成。
- TTL 仍由 `LOGIN_USER_TTL=36000` 分钟控制，不是目标契约的 1800 秒。
- 拦截器续期仍是 `HGETALL` 后 `EXPIRE`，尚未原子化。
- 登出尚未实现。
- 401 目前只有状态码，没有统一 JSON 响应体。

### 11.3 验证码

已完成：

- 手机号 60 秒冷却。
- 手机号每小时最多 5 次。
- IP 每小时最多 20 次。
- 验证码有效期 120 秒。
- 最多错误 5 次。
- 正确验证码原子删除，不能重放。

仍暂缓：

- 验证码仍返回前端并写入明文日志。
- 限流失败当前返回业务失败结果，不是 HTTP 429。
- 尚未使用真实 Redis 做 Lua 脚本集成测试。

### 11.4 接口访问

仍需完成：

- 公开接口应允许匿名访问。
- 受保护接口无 Token 返回 401。
- 已登录但权限不足返回 403。
- 受保护接口遇到 Redis 故障返回 503。
- 新增接口默认受保护，不因通配符意外公开。

## 12. 高频面试问答

### 12.1 为什么 MySQL 写入后不能马上写 Redis？

因为数据库事务可能尚未提交或最终回滚。正确顺序是 MySQL 事务成功提交后，再签发 Redis Token。Redis 会话是 MySQL 用户数据的派生状态，不能先于权威数据生效。

### 12.2 写 MySQL 成功、写 Redis 失败要不要回滚 MySQL？

不要。用户数据已经可靠提交，会话签发失败不应抹掉用户。可以返回登录失败或 503，让用户重试。这里不需要分布式事务。

### 12.3 为什么不用双写分布式事务？

登录会话不是必须与用户表强一致的核心业务数据。让 MySQL 作为事实来源、Redis 作为会话派生态，比引入分布式事务更简单，也更容易恢复。

### 12.4 为什么 `HSET` 后 `EXPIRE` 有问题？

两次命令不是原子的。如果 `HSET` 成功而 `EXPIRE` 失败，可能产生没有过期时间的 Token。优先使用 `SET key value EX ttl`，读取续期使用 `GETEX` 或 Lua。

### 12.5 为什么验证码成功后要删除？

验证码是一次性凭据。不删除会导致它在 TTL 内被重复使用。更好的做法是原子比较并删除，同时限制错误次数。

### 12.6 为什么推荐 Redis 不透明 Token 而不是 JWT？

当前是单体应用，需要强撤销和多设备管理。Redis 不透明 Token 可以直接删除、续期和查看会话。JWT 的优势主要在分布式验签和标准生态，但它不会自动解决撤销问题。

### 12.7 JWT 是不是天然比 Redis Token 安全？

不是。JWT 只是不同的会话权衡。它需要正确处理签名算法、`iss`、`aud`、`exp`、密钥轮换、撤销和 Refresh Token 轮换。使用错误时风险同样很高。

### 12.8 什么是滑动过期和绝对过期？

滑动过期是用户每次访问就延长空闲 TTL。绝对过期是从登录开始计算的最大有效期，无论用户多活跃，到达上限都必须重新认证。两者结合可以降低长期被盗 Token 的风险。

### 12.9 401、403 和 503 怎么区分？

401 表示没有有效身份；403 表示身份有效但权限不足；503 表示认证依赖的基础设施不可用。Redis 故障不应返回 401。

### 12.10 为什么 Token 请求头不要盲目加 `Bearer`？

`Bearer` 是 OAuth2 的授权方案语义。如果项目契约规定 `authorization: <token>`，客户端和服务端必须保持一致。不要一边发送 `Bearer <token>`，另一边按原始 Token 解析。

### 12.11 为什么 Redis 中最好存 Token 哈希？

如果 Redis 只读泄露，原始 Token 可以直接被使用。存 `SHA-256(Token)` 后，攻击者拿到哈希也不能直接完成认证。这是纵深防御，不替代 HTTPS 和最小权限。

### 12.12 IP 和 User-Agent 能不能作为认证因素？

不能单独作为认证因素，因为它们可能被伪造或变化。它们适合作为风险信号、审计信息和异常登录判定依据。

### 12.13 为什么 MD5 加盐也不能存密码？

盐只能防止相同密码得到相同摘要，不能弥补 MD5 计算速度过快的问题。密码需要 Argon2id、bcrypt、scrypt 或 PBKDF2 这类慢哈希。

### 12.14 OAuth2 和 OIDC 有什么区别？

OAuth2 是授权框架，解决“客户端可以获得什么访问权限”；OIDC 在 OAuth2 之上提供身份认证层，解决“用户是谁”。第三方登录通常使用 OIDC，而不是只使用 OAuth2。

### 12.15 Passkey 为什么抗钓鱼？

Passkey 的私钥保存在认证器内，签名结果与 RP ID、Origin 和 challenge 绑定。攻击者把用户引导到伪造站点时，认证器不会对错误 Origin 生成有效认证结果，也不会把私钥发送给服务器。

## 13. 参考资料

官方规范与安全指南：

- OWASP Authentication Cheat Sheet  
  https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html
- OWASP Session Management Cheat Sheet  
  https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html
- OWASP Password Storage Cheat Sheet  
  https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html
- OWASP Multifactor Authentication Cheat Sheet  
  https://cheatsheetseries.owasp.org/cheatsheets/Multifactor_Authentication_Cheat_Sheet.html
- OWASP JSON Web Token Cheat Sheet  
  https://cheatsheetseries.owasp.org/cheatsheets/JSON_Web_Token_Cheat_Sheet.html
- OWASP OAuth 2.0 Cheat Sheet  
  https://cheatsheetseries.owasp.org/cheatsheets/OAuth2_Cheat_Sheet.html
- OWASP Passkey Security Cheat Sheet  
  https://cheatsheetseries.owasp.org/cheatsheets/Passkey_Security_Cheat_Sheet.html
- OWASP CSRF Prevention Cheat Sheet  
  https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html

协议与标准：

- NIST SP 800-63B-4  
  https://pages.nist.gov/800-63-4/sp800-63b.html
- W3C Web Authentication Level 3  
  https://www.w3.org/TR/webauthn-3/
- OAuth 2.0 Security Best Current Practice, RFC 9700  
  https://www.rfc-editor.org/rfc/rfc9700.html
- JWT Best Current Practices, RFC 8725  
  https://www.rfc-editor.org/rfc/rfc8725.html
- FIDO Passkeys  
  https://fidoalliance.org/passkeys/
