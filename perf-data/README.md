# HMDP Plus 秒杀并发测试

## 已准备内容

- `users.csv`：1000 个测试用户，手机号范围 `19980000001` 到 `19980001000`。
- `hmdp-seckill.postman_collection.json`：可直接导入 Postman 的测试集合。
- 登录令牌已经写入 Redis 的 `login:token:{token}` Hash，默认刷新后有效期约为 25 天。
- 本次正式测试优惠券：`202612120000000004`，初始库存 `100`，允许等级 `1,2`，当前已按测试结果售罄。
- 本次冒烟测试优惠券：`202612120000000003`，初始库存 `3`，当前已按测试结果售罄。

当前服务已经以 `perf` profile 启动：

```text
http://localhost:8085
```

准备用户接口：

```text
POST /perf/users/prepare?count=1000&startIndex=1&phonePrefix=1998&level=1&outputFile=perf-data/users.csv
```

该接口只允许在 `perf` profile 下使用。再次执行会重写 `users.csv`，但已存在的手机号会复用，不会重复创建数据库用户。

## 导入 Postman

1. 导入 `hmdp-seckill.postman_collection.json`。
2. 打开集合变量，确认 `baseUrl` 和 `voucherId`。
3. 先运行 `00 准备与环境检查`，确认健康状态和优惠券信息。
4. 功能验证时选择 `01 完整链路`，在 Collection Runner 中导入 `users.csv`，先运行 1 到 10 次迭代。
5. 并发验证时在 Postman Performance 中选择 `01 完整链路`，导入同一个 CSV，并配置虚拟用户数。

`01 完整链路` 每个迭代执行两个请求：

1. 使用当前 CSV 用户的 `loginToken` 领取秒杀访问令牌。
2. 使用刚领取的访问令牌调用秒杀下单接口。

`02 仅下单` 使用预请求脚本先领取令牌，再只记录下单请求的响应，适合单独压测下单接口。

## IP 限流说明

当前代码对两个接口都执行限流：

- `GET /voucher-order/seckill/token/{voucherId}`：`RateLimitScene.ISSUE_TOKEN`
- `POST /voucher-order/seckill/{voucherId}`：`RateLimitScene.SECKILL_ORDER`

限流同时检查 IP 和用户。默认配置下，同一张券的同一 IP 在 5 秒内只有 3 个令牌桶容量，因此单台电脑不带来源 IP 隔离时，很快就会触发 `10007` IP 限流。

测试集合中的 `simulateIp=true` 会按 `phone` 生成稳定的 `X-Forwarded-For`，使每个测试用户使用不同 IP。使用手机号而不是超长雪花 `userId`，可以避免 JavaScript 对 64 位整数做数字转换时丢失精度。当前 `RedisRateLimitHandler` 会优先读取该请求头，所以这套方式能在一台电脑上运行。

这个方案只适用于测试环境。生产环境必须由 Nginx 或可信网关覆盖 `X-Forwarded-For`，不能直接信任客户端提交的值，否则攻击者可以伪造来源 IP 绕过限流。

如果设置 `simulateIp=false`，所有请求都会使用本机真实来源 IP，更能反映未加代理隔离时的限制效果，但 1000 个用户不可能在短时间内都通过。

## 并发结果怎么看

测试券库存只有 100。使用 1000 个用户并发下单时：

- 预期最多约 100 个请求成功。
- 其余请求可能返回库存不足、重复下单等正常业务失败。
- 如果大量出现“令牌校验失败”或“限流”，说明测试准备或 IP 策略还有问题。

访问令牌默认有效 30 秒，而且下单成功校验后会被立即删除，是一次性令牌。不要在一个用户上反复复用同一个访问令牌。

Postman 由当前电脑发起所有连接，能够验证接口并发逻辑，但压测结果也会受 Postman、本机 CPU、网络和 JVM 客户端资源影响。需要正式容量数据时，建议把相同 CSV 导入 JMeter 或 k6，从独立压测机发起请求。

## 免费并发测试

Postman Performance 套餐需要付费时，可以使用免费的 Apache JMeter 测试方案：

- `hmdp-seckill.jmx`：1000 用户并发测试计划。
- `run-jmeter.ps1`：一键启动脚本。
- `JMETER-README.md`：安装、运行和结果查看说明。
