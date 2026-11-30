# W1-4 登录、商户与优惠券链路记录

> 记录时间：2026-11-30 20:16-20:27  
> 验证环境：后端 `http://127.0.0.1:8085`，前端 `http://localhost:5173`  
> 凭据说明：验证码和登录 Token 只用于当次请求，未写入文档。

## 完成结论

| 链路 | 状态 | 关键结果 |
|---|---|---|
| 登录 | 通过 | 验证码获取成功，登录成功，返回 32 位 Token |
| 商户详情 | 通过 | 返回商户 ID `1`，名称 `103茶餐厅` |
| 商户类型 | 通过 | 返回 10 条商户类型 |
| 优惠券 | 功能通过 | 创建普通券成功，返回 ID `2`；店铺券列表可查询到新券 |

当前 W1-4 已完成 3 条业务链路，剩余秒杀和订单两条链路。

## 登录链路

### 获取验证码

```http
POST /user/code?phone=13686869696
```

实测结果：

- `success=true`
- 响应中包含验证码
- 验证码未持久化保存

### 用户登录

```http
POST /user/login
Content-Type: application/json

{"phone":"13686869696","code":"<当次验证码>"}
```

实测结果：

- `success=true`
- 返回 Token
- Token 长度为 32
- 后续请求使用请求头 `authorization: <token>`
- Token 值未写入文档

**结论：登录链路通过。**

## 商户链路

### 商户详情

```http
GET /shop/1
authorization: <token>
```

实测结果：

- `success=true`
- `data.id=1`
- `data.name=103茶餐厅`

### 商户类型

```http
GET /shop-type/list
authorization: <token>
```

实测结果：

- `success=true`
- 返回类型数量为 10

**结论：商户详情和商户类型接口通过。**

## 优惠券链路

### 创建普通优惠券

```http
POST /voucher
Content-Type: application/json
```

请求数据：

```json
{
  "shopId": 1,
  "title": "W1-4 普通测试券 20261130202644",
  "subTitle": "功能冒烟测试",
  "rules": "W1-4 测试数据",
  "payValue": 1,
  "actualValue": 10,
  "type": 0,
  "status": 1
}
```

实测结果：

- HTTP 状态码为 `200`
- `success=true`
- 新优惠券 ID 为 `2`

### 查询店铺优惠券

```http
GET /voucher/list/1
```

实测结果：

- HTTP 状态码为 `200`
- `success=true`
- 返回结果包含 ID `2`、标题
  `W1-4 普通测试券 20261130202644`
- 返回结果中还包含已有优惠券 `80元代金券`

### 数据核对

直接只读查询四个优惠券分片后确认：

- ID `1` 位于 `hmdp_1.tb_voucher_0`
- ID `2` 位于 `hmdp_0.tb_voucher_1`
- ID `1` 的秒杀明细位于 `hmdp_1.tb_seckill_voucher_0`
- ID `2` 是普通券，没有秒杀明细

这说明测试券已通过业务接口正确落库，没有采用直接写分片表的方式。

### 已知异常

`GET /voucher/list/1` 对每个优惠券返回了两条相同记录。数据库物理表中
并没有产生重复券，异常发生在跨分片查询与
`tb_voucher LEFT JOIN tb_seckill_voucher` 的结果展开阶段。

该问题不影响“创建券 -> 查询到券”的功能判定，但说明优惠券列表查询仍需修复。
后续秒杀和订单测试应使用明确的 `voucherId`，避免依赖列表中的重复行。

## 记录边界

- 本记录验证的是接口和登录状态可用性。
- 没有保存验证码、Token 或完整认证请求。
- 已执行优惠券创建和列表查询，没有执行秒杀下单和订单查询链路。
- 没有将本次单次响应耗时作为性能结论。
