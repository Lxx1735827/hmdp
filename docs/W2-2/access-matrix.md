# 接口访问矩阵

> 适用范围：`hmdp-core-service` 当前 Controller 路由。
>
> 原则：默认拒绝。只有明确列入公开白名单的“HTTP 方法 + 路径”才允许匿名访问。

## 访问级别

| 级别 | 含义 |
|---|---|
| 公开 | 不要求 Token。携带有效 Token 时解析登录用户；未携带或 Token 无效时按匿名访问处理 |
| 登录 | 必须携带有效 Token，否则返回 HTTP 401 |
| 登录且后续管理员 | 当前阶段至少要求登录；现有系统尚无角色模型，后续需要补管理员权限校验 |
| 开发接口 | 至少要求登录，生产环境应关闭或迁移到受控管理入口 |

## 全局规则

1. 公开规则必须同时匹配 HTTP 方法和路径，不能只按路径前缀放行。
2. `OPTIONS /**` 允许匿名访问，避免 CORS 预检请求被登录拦截器阻断。
3. 未命中任何公开规则的业务接口默认归为“登录”。
4. 公开接口携带无效 Token 时不返回 401，按匿名请求继续处理。
5. 公开接口携带有效 Token 时仍建立 `UserHolder` 并按统一策略续期。
6. `/actuator/**` 属于基础设施接口，不纳入业务 Token 矩阵，应由管理端口、网关或网络访问控制保护。

## 公开白名单

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/user/code` | 获取登录验证码 |
| POST | `/user/login` | 登录并获取 Token |
| GET | `/shop-type/list` | 查询店铺类型 |
| GET | `/shop/{id}` | 查询店铺详情 |
| GET | `/shop/of/type` | 按类型分页查询店铺 |
| GET | `/shop/of/name` | 按名称分页查询店铺 |
| POST | `/voucher/get` | 按优惠券 ID 查询秒杀券详情，只读操作 |
| GET | `/voucher/list/{shopId}` | 查询店铺优惠券 |
| GET | `/blog/hot` | 查询热门博客 |
| OPTIONS | `/**` | CORS 预检请求 |

## 用户接口

| 方法 | 路径 | 访问级别 | 说明 |
|---|---|---|---|
| POST | `/user/code` | 公开 | 获取验证码 |
| POST | `/user/login` | 公开 | 登录并签发 Token |
| POST | `/user/logout` | 登录 | 注销当前 Token |
| GET | `/user/me` | 登录 | 查询当前登录用户 |
| GET | `/user/info/{id}` | 登录 | 查询用户详情 |
| POST | `/user/level/update` | 登录 | 更新当前用户等级 |
| GET | `/user/{id}` | 登录 | 查询指定用户 |
| POST | `/user/sign` | 登录 | 当前用户签到 |
| GET | `/user/sign/count` | 登录 | 当前用户签到统计 |

## 店铺与分类接口

| 方法 | 路径 | 访问级别 | 说明 |
|---|---|---|---|
| GET | `/shop-type/list` | 公开 | 查询店铺类型 |
| GET | `/shop/{id}` | 公开 | 查询店铺详情 |
| GET | `/shop/of/type` | 公开 | 按类型查询店铺 |
| GET | `/shop/of/name` | 公开 | 按名称查询店铺 |
| POST | `/shop` | 登录且后续管理员 | 新增店铺 |
| PUT | `/shop` | 登录且后续管理员 | 更新店铺 |

## 博客接口

| 方法 | 路径 | 访问级别 | 说明 |
|---|---|---|---|
| POST | `/blog` | 登录 | 发布博客 |
| PUT | `/blog/like/{id}` | 登录 | 点赞或取消点赞 |
| GET | `/blog/of/me` | 登录 | 查询当前用户博客 |
| GET | `/blog/hot` | 公开 | 查询热门博客 |
| GET | `/blog/{id}` | 登录 | 当前业务基线仍要求登录 |
| GET | `/blog/likes/{id}` | 登录 | 查询点赞用户 |
| GET | `/blog/of/user` | 登录 | 查询指定用户的博客 |
| GET | `/blog/of/follow` | 登录 | 查询关注流 |

`BlogCommentsController` 当前没有任何路由方法，因此暂不生成访问规则。后续新增评论接口时默认按“登录”处理。

## 关注接口

| 方法 | 路径 | 访问级别 | 说明 |
|---|---|---|---|
| PUT | `/follow/{id}/{isFollow}` | 登录 | 关注或取关 |
| GET | `/follow/or/not/{id}` | 登录 | 查询当前用户是否关注目标用户 |
| GET | `/follow/common/{id}` | 登录 | 查询共同关注 |

## 上传接口

| 方法 | 路径 | 访问级别 | 说明 |
|---|---|---|---|
| POST | `/upload/blog` | 登录 | 上传图片 |
| GET | `/upload/blog/delete` | 登录 | 删除图片 |

`GET /upload/blog/delete` 当前是会产生副作用的 GET，不符合 HTTP 语义。本任务先要求登录，后续建议改为 `DELETE /upload/blog`。

## 优惠券接口

| 方法 | 路径 | 访问级别 | 说明 |
|---|---|---|---|
| POST | `/voucher/get` | 公开 | 按优惠券 ID 查询秒杀券详情 |
| POST | `/voucher/seckill` | 登录且后续管理员 | 新增秒杀券 |
| POST | `/voucher/update/seckill` | 登录且后续管理员 | 更新秒杀券 |
| POST | `/voucher/update/seckill/stock` | 登录且后续管理员 | 更新秒杀券库存 |
| POST | `/voucher` | 登录且后续管理员 | 新增普通优惠券 |
| GET | `/voucher/list/{shopId}` | 公开 | 查询店铺优惠券 |
| POST | `/voucher/subscribe` | 登录 | 订阅优惠券 |
| POST | `/voucher/unsubscribe` | 登录 | 取消订阅 |
| POST | `/voucher/get/subscribe/status` | 登录 | 查询当前用户订阅状态 |
| POST | `/voucher/get/subscribe/status/batch` | 登录 | 批量查询当前用户订阅状态 |
| POST | `/voucher/delay/voucher/reminder` | 登录 | 设置优惠券提醒 |

## 优惠券订单接口

| 方法 | 路径 | 访问级别 | 说明 |
|---|---|---|---|
| GET | `/voucher-order/seckill/token/{id}` | 登录 | 获取秒杀业务访问令牌 |
| POST | `/voucher-order/seckill/{id}` | 登录 | 创建秒杀订单 |
| POST | `/voucher-order/get/seckill/voucher/order-id` | 登录 | 查询当前用户秒杀订单 |
| POST | `/voucher-order/get/seckill/voucher/order-id/by/voucher-id` | 登录 | 按优惠券查询当前用户秒杀订单 |
| POST | `/voucher-order/cancel` | 登录 | 取消订单 |
| POST | `/voucher-order/reconciliation/task/all` | 登录且后续管理员 | 触发全量对账任务 |

秒杀接口中的 `accessToken` 查询参数属于秒杀业务令牌，与本任务规定的登录 Token 是两种不同凭证。

## 测试接口

| 方法 | 路径 | 访问级别 | 说明 |
|---|---|---|---|
| ANY | `/test/meter` | 开发接口 | 指标测试入口，生产环境应关闭或增加管理员权限 |

## 实现检查

1. 使用方法敏感的 `RequestMatcher` 或等价规则实现公开白名单。
2. 禁止继续使用 `/shop/**`、`/voucher/**`、`/upload/**` 这种整段排除。
3. 增加自动化断言，证明 `POST /shop`、`POST /voucher/seckill`、`POST /upload/blog` 在不带 Token 时返回 401。
4. 增加自动化断言，证明 `GET /shop/{id}`、`GET /voucher/list/{shopId}`、`GET /blog/hot` 在不带 Token 时可以访问。
