# W1-4 优惠券链路执行指南

## 结论

数据库中没有优惠券时，优先通过业务接口创建测试券，不要直接向
`tb_voucher_*` 或 `tb_seckill_voucher_*` 执行 `INSERT`。

> 2026-11-30 实测时接口已经能查询到一张 `80元代金券`。随后已通过
> `POST /voucher` 创建 ID 为 `2` 的 W1-4 普通测试券，并确认其落在
> `hmdp_0.tb_voucher_1`。当前列表接口还存在每条券重复返回两次的异常，
> 详见 `coupon-chain-result.md`。

原因：

1. `tb_voucher`、`tb_seckill_voucher` 都按 ID 分库分表，手写数据容易落错分片。
2. 秒杀券创建时还要初始化 Redis 库存、缓存和延迟提醒等运行态数据。
3. 直接写库后可能需要重启服务、清理 Redis 并重新加载布隆过滤器，容易产生脏数据。

## 推荐执行顺序

1. 用普通券验证“创建券 -> 查询店铺券列表”链路。
2. 再创建一张秒杀券，验证券记录和 Redis 库存。
3. W1-4 冒烟测试只使用 1 个线程，先确认功能正确。
4. 功能稳定后，再单独创建 JMeter 并发测试场景。

## 当前环境

- 后端：`http://localhost:8085`
- 测试店铺：`shopId = 1`
- 创建接口不需要前端页面，可直接用 PowerShell、Postman 或 JMeter 调用。
- 如果鉴权拦截器要求登录，请将登录得到的 Token 放入 `authorization` 请求头。

## 1. 创建普通优惠券

```powershell
$base = "http://localhost:8085"
$headers = @{
    "Content-Type" = "application/json"
}

$ordinaryCoupon = @{
    shopId      = 1
    title       = "W1-4 普通测试券"
    subTitle    = "功能冒烟测试"
    rules       = "W1-4 测试数据"
    payValue    = 1
    actualValue = 10
    type        = 0
    status      = 1
} | ConvertTo-Json

$createResult = Invoke-RestMethod `
    -Method Post `
    -Uri "$base/voucher" `
    -Headers $headers `
    -Body $ordinaryCoupon

$createResult | ConvertTo-Json -Depth 10
```

### 判定标准

- HTTP 状态码为 `200`。
- 响应中包含新优惠券 ID。
- 接口没有返回参数校验错误或分片路由错误。

## 2. 查询店铺优惠券列表

```powershell
$voucherList = Invoke-RestMethod `
    -Method Get `
    -Uri "$base/voucher/list/1"

$voucherList | ConvertTo-Json -Depth 10
```

### 判定标准

- HTTP 状态码为 `200`。
- 返回列表中包含 `W1-4 普通测试券`。
- `shopId`、金额、类型和状态与创建请求一致。

## 3. 创建秒杀测试券

秒杀券属于“秒杀链路”的前置数据。当前时间可按实际执行时间调整，
确保 `beginTime` 早于当前时间、`endTime` 晚于当前时间。

```powershell
$seckillCoupon = @{
    shopId        = 1
    title         = "W1-4 秒杀测试券"
    subTitle      = "秒杀链路测试"
    rules         = "W1-4 测试数据"
    payValue      = 1
    actualValue   = 10
    type          = 1
    status        = 1
    stock         = 100
    beginTime     = "2026-11-29 00:00:00"
    endTime       = "2026-12-07 23:59:59"
    allowedLevels = "1,2,3,4,5,6,7,8,9,10"
    minLevel      = 1
} | ConvertTo-Json

$seckillResult = Invoke-RestMethod `
    -Method Post `
    -Uri "$base/voucher/seckill" `
    -Headers $headers `
    -Body $seckillCoupon

$seckillResult | ConvertTo-Json -Depth 10
```

### 判定标准

- HTTP 状态码为 `200`。
- 响应中包含秒杀券 ID。
- 店铺券列表中能看到秒杀券。
- 需要进一步核对时，可用新 ID 调用 `POST /voucher/get` 查询券详情。

## 4. 使用 JMeter 测试是否可行

可行，而且推荐分两个阶段使用：

### 阶段一：W1-4 功能冒烟

- 线程数：`1`
- Ramp-up：`1` 秒
- 循环次数：`1`
- 请求顺序：
  1. `POST /voucher` 创建普通券。
  2. `GET /voucher/list/1` 查询券列表。
  3. `POST /voucher/seckill` 创建秒杀券。
  4. `POST /voucher/get` 查询秒杀券详情。
- 断言：
  - HTTP 状态码为 `200`。
  - 创建接口返回有效 ID。
  - 列表响应包含本次创建的券标题。
  - 秒杀券库存、开始时间和结束时间符合测试数据。

测试标题建议加时间戳，例如
`W1-4 ordinary ${__time(yyyyMMddHHmmss)}`，避免重复执行后无法区分数据。

### 阶段二：后续并发测试

- 使用独立测试库或可重复初始化的环境。
- 提前准备多个测试用户 Token，不能所有虚拟用户共用同一个用户。
- 秒杀并发测试使用 Synchronizing Timer 让请求同时发出。
- 首轮先用 `10` 个线程确认无异常，再逐步增加到 `50`、`100`。
- 非 GUI 执行示例：

```powershell
jmeter -n `
  -t .\coupon-smoke.jmx `
  -l .\results\coupon-smoke.jtl `
  -e `
  -o .\results\coupon-smoke-report
```

## 注意事项

- JMeter 适合同一套 HTTP 接口做功能冒烟和并发压测，但不能替代业务数据准备。
- 每次压测前要恢复秒杀库存和相关 Redis 状态，否则第二次结果不可比较。
- 不要直接删除分片表数据作为常规清理方式。优先使用独立测试库、重新初始化环境，
  或通过业务提供的上下架、库存更新接口处理。
- W1-4 先完成普通券创建和列表查询，再进入秒杀和订单链路。

