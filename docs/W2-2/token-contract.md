# 登录 Token 契约

> 契约版本：`W2-2-AUTH-v1`
>
> 适用范围：用户登录态认证。本文中的 Token 仅指 `authorization` 请求头中的登录 Token，不包括秒杀业务使用的 `accessToken`。
>
> 实施状态：本文是目标契约，不代表当前代码已经全部实现。当前仍使用 UUID Token、Redis Hash 和 `LOGIN_USER_TTL=36000` 分钟；登录写入已用 Lua 原子化，但拦截器续期尚未原子化，登出也尚未实现。

## 设计选择

| 项目 | 固定值 |
|---|---|
| Token 类型 | 随机不透明 Token |
| Token 生成 | 32 字节 `SecureRandom`，Base64URL 编码，不带填充 |
| Token 长度 | 43 个字符 |
| 格式约束 | `^[A-Za-z0-9_-]{43}$` |
| 请求头名称 | `authorization` |
| 请求头值 | 原始 Token，不加 `Bearer` |
| Redis Key 前缀 | `login:token:` |
| Redis Key | `login:token:{token}` |
| Redis Value | `UserDTO` JSON |
| TTL | 1800 秒 |
| 过期模式 | 滑动过期，每次有效鉴权请求续期 |
| 注销方式 | 删除当前 Token 对应的 Redis Key |

本任务不使用 JWT。服务端以 Redis 作为登录会话的权威来源，注销和强制失效都通过删除 Redis Key 完成。

## Redis 数据模型

Value 只包含渲染当前登录态需要的最小用户信息：

```json
{
  "id": 1001,
  "nickName": "test-user",
  "icon": "/imgs/icons/example.png"
}
```

约束：

1. 不保存手机号、密码、验证码或其他敏感字段。
2. 登录签发时使用一次 `SET key value EX 1800` 原子写入 Key、JSON 值和 TTL。
3. 不存在没有 TTL 的登录 Token Key。
4. 当前 Hash 结构迁移到字符串 JSON 后，已有登录会话全部失效，用户需要重新登录。

## 登录契约

请求：

```http
POST /user/login
Content-Type: application/json
```

成功响应：

```http
HTTP/1.1 200 OK
Content-Type: application/json;charset=UTF-8
```

```json
{
  "success": true,
  "data": "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-abcde"
}
```

返回成功后必须同时满足：

1. `data` 是符合格式约束的原始 Token。
2. `login:token:{token}` 已写入 Redis。
3. Redis `TTL` 大于 0 且不超过 1800 秒。

## 请求鉴权契约

受保护接口示例请求：

```http
GET /user/me
authorization: AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-abcde
```

服务端处理顺序固定为：

```text
读取 authorization
  -> 去除首尾空白
  -> 检查 Token 格式
  -> Redis 原子读取并续期
  -> 反序列化 UserDTO
  -> 写入 UserHolder
  -> 放行请求
  -> afterCompletion 无条件清理 UserHolder
```

读取和续期应使用 `GETEX key EX 1800`、等价 Spring Data Redis API 或 Lua 脚本一次完成。Redis 版本低于 6.2 时使用 Lua 脚本，不允许采用无保护的“先 GET，再 EXPIRE”两步写法。

## Token 有效性

| 条件 | 结果 |
|---|---|
| Token 为空或只有空白 | 无效 |
| 不符合 43 位 Base64URL 格式 | 无效，不查询 Redis |
| Redis Key 不存在 | 无效 |
| Redis Key 已过期 | 无效 |
| Redis Value 不是合法 `UserDTO` JSON | 无效，并删除损坏 Key |
| Redis 可读取且 JSON 可反序列化 | 有效，续期 TTL 并写入 `UserHolder` |

公开接口上的无效 Token 按匿名访问处理。受保护接口上的无效 Token 统一返回 401，不区分“缺失、伪造、过期、损坏”。

## TTL 契约

1. 登录签发时 TTL 固定为 1800 秒。
2. 每次收到有效 Token 时，将 TTL 重置为 1800 秒。
3. 公开接口携带有效 Token 时同样续期。
4. 30 分钟无有效请求后会话自动过期。
5. 本任务不设置绝对最长会话时长，后续如有安全要求可增加“签发时间 + 最大寿命”。

## 401 响应契约

```http
HTTP/1.1 401 Unauthorized
Content-Type: application/json;charset=UTF-8
```

```json
{
  "success": false,
  "errorMsg": "未登录或登录已过期"
}
```

以下情况必须返回上述响应：

1. 受保护接口没有 `authorization` 请求头。
2. Token 格式错误。
3. Token 对应 Redis Key 不存在或已经过期。
4. Token 对应的数据损坏且无法恢复。

如果受保护接口在鉴权时发现 Redis 本身不可用，不应伪装成未登录，应返回 HTTP 503：

```json
{
  "success": false,
  "errorMsg": "鉴权服务暂不可用"
}
```

公开接口遇到 Redis 故障时按匿名请求继续处理，因为公开接口本身不依赖登录态。登录签发过程中如果 Redis 写入失败，应返回 HTTP 503，并且不得向客户端返回一个未落库的 Token。

## 注销契约

请求：

```http
POST /user/logout
authorization: {当前用户Token}
```

处理规则：

1. 注销接口本身属于受保护接口。
2. 鉴权通过后删除 `login:token:{token}`。
3. 成功响应为 HTTP 200 和 `{"success":true}`。
4. 注销只影响当前 Token，不删除同一用户在其他客户端签发的 Token。
5. 注销后再次使用该 Token 访问受保护接口返回 401。

## 生命周期

```text
登录
  -> SecureRandom 生成 Token
  -> SET login:token:{token} = UserDTO JSON EX 1800
  -> Result.data 返回 Token

访问
  -> authorization = Token
  -> GETEX login:token:{token} EX 1800
  -> UserHolder.saveUser(UserDTO)
  -> Controller
  -> UserHolder.removeUser()

注销
  -> DEL login:token:{token}
  -> 后续请求无法读取 Key，返回 401
```

## 安全约束

1. 日志中禁止输出完整 Token，只允许记录 Key 前缀或脱敏摘要。
2. Token 不得由用户 ID、手机号、时间戳或可预测随机数直接生成。
3. 数据库或日志不得保存明文登录 Token。
4. 前端收到 401 后应清理本地 Token，并跳转登录页或重新执行登录流程。

## 验收命令

登录后检查 Redis：

```text
GET login:token:{token}
TTL login:token:{token}
```

预期：

```text
GET 返回 UserDTO JSON
TTL 返回 0 < ttl <= 1800
```

无 Token 访问受保护接口：

```text
curl -i http://localhost:8085/user/me
```

预期：

```text
HTTP/1.1 401
{"success":false,"errorMsg":"未登录或登录已过期"}
```
