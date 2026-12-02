# W2-2 登录鉴权独立重写

> 对应任务：`W2 / 鉴权与缓存 / W2-2`
>
> 目标：实现 Token 生成、Redis 存储、请求鉴权和过期策略，并保证未登录访问受保护接口返回未授权。

## 已固定的设计

1. 登录态使用“随机不透明 Token + Redis”实现，不引入 JWT。
2. 前端继续通过 `authorization` 请求头传递原始 Token，不增加 `Bearer` 前缀。
3. Redis Key 使用 `login:token:{token}`，Value 保存 `UserDTO` JSON，并强制设置 TTL。
4. 登录会话采用 30 分钟滑动有效期，每次有效鉴权请求都会原子续期。
5. 公开接口不要求 Token；受保护接口缺少、伪造或使用过期 Token 时统一返回 HTTP 401。
6. 登出删除当前 Token，其他设备或浏览器的登录会话不受影响。
7. 本任务只实现身份认证。管理员角色、接口级 RBAC 和多设备会话管理属于后续任务。

## 产出索引

| 文档 | 内容 |
|---|---|
| [access-matrix.md](access-matrix.md) | 当前 Controller 全部路由的访问级别、公开白名单和例外说明 |
| [token-contract.md](token-contract.md) | Token 格式、Redis Key 与 Value、请求头、TTL、续期、注销和响应契约 |
| [interview-qa.md](interview-qa.md) | 登录鉴权逻辑总结与 108 道面试问答 |

## 验收对照

| 验收项 | 对应契约 | 状态 |
|---|---|---|
| Token 写入 Redis 并设置 TTL | `token-contract.md` 的登录与 Redis 模型 | 契约已固定 |
| 未登录访问受保护接口返回未授权 | `token-contract.md` 的 401 响应 | 契约已固定 |
| 公开接口与受保护接口边界清晰 | `access-matrix.md` | 矩阵已整理 |
| 注销后 Token 立即失效 | `token-contract.md` 的注销契约 | 契约已固定 |

## 现行实现差异

当前 [MvcConfig.java](../../hmdp-core-service/src/main/java/org/javaup/config/MvcConfig.java) 仍然整段排除 `/shop/**`、`/voucher/**` 和 `/upload/**`，会把部分写接口错误地当作公开接口；同时登出接口尚未实现，401 也没有 JSON 响应体。实现时应以本目录的两份文档为准。
