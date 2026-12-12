# HMDP Plus 免费秒杀并发测试

JMeter 是 Apache 开源软件，不需要购买 Postman Performance 套餐。

## 文件

- `hmdp-seckill.jmx`：完整测试计划。
- `run-jmeter.ps1`：命令行启动脚本。
- `users.csv`：1000 个测试用户，每个用户对应一个唯一令牌。

测试计划会为每个线程读取一条 CSV，然后依次执行：

1. 根据手机号生成稳定的 `X-Forwarded-For`，模拟一个独立客户端 IP。
2. 使用 `loginToken` 请求一次性秒杀访问令牌。
3. 仅在令牌获取成功后，使用该令牌提交一笔秒杀订单。

默认每个线程只执行一次，因此 1000 个线程会消耗 1000 条用户数据。

## 限流说明

领令牌和下单接口都会同时执行 IP、用户两个维度的限流：

- IP：每 5 秒 3 次。
- 用户：每 60 秒 5 次。

测试计划为每个手机号生成稳定的模拟 IP，所以一台电脑可以模拟多个独立用户并发。该方式依赖服务优先读取 `X-Forwarded-For`，仅适用于当前测试环境；生产环境不能信任客户端传入的 `X-Forwarded-For`。

## 安装 JMeter

JMeter 已下载到当前电脑：

```text
D:\codex\tools\apache-jmeter-5.6.3
```

如需重新安装，可从 Apache 官网下载 JMeter 二进制包并解压：

```text
https://jmeter.apache.org/download_jmeter.cgi
```

启动脚本已经默认使用上述便携版路径，不需要把 JMeter 加入 PATH。

## 运行测试

先在项目根目录完成 10 用户验证：

```powershell
powershell -ExecutionPolicy Bypass -File .\perf-data\run-jmeter.ps1 `
  -Users 10 `
  -RampUp 1
```

确认令牌和下单一共 20 个采样、0 个断言失败后，再运行 1000 用户：

```powershell
powershell -ExecutionPolicy Bypass -File .\perf-data\run-jmeter.ps1 `
  -Users 1000 `
  -RampUp 5
```

`RampUp=5` 表示约 5 秒启动 1000 个线程。当前机器实测 `RampUp=1` 会在约 20 毫秒内集中建立 1000 个连接，其中 244 个请求因超过本机 Tomcat/Windows 的瞬时接收能力而被拒绝，因此推荐从 `RampUp=5` 开始。

脚本默认券号是 `202612120000000004`。该券已经完成本次测试并售罄；再次测试时必须新建或重置一张专用测试券，并通过 `-VoucherId` 指定新券号。不要直接重复使用已有订单的券，也不要用简单改库存绕过业务状态。

## 常用参数

```powershell
-Users 1000
-RampUp 5
-Loops 1
-VoucherId 202612120000000004
-Jmeter "D:\codex\tools\apache-jmeter-5.6.3\bin\jmeter.bat"
```

每轮测试都会生成独立的 JTL 文件和 HTML 报告，不会覆盖上一轮结果。

## 本次正式结果

- JTL：[jmeter-20261212-215139.jtl](jmeter-20261212-215139.jtl)
- HTML：[jmeter-report-20261212-215139/index.html](jmeter-report-20261212-215139/index.html)
- 参数：1000 用户、`RampUp=5`、每用户 1 次、测试券 `202612120000000004`。
- 采样：令牌 1000 次，下单 756 次，共 1756 次。
- 令牌：756 次成功，244 次 `HttpHostConnectException`；失败线程没有继续下单。
- 下单：756 次均返回 HTTP 200 且通过断言。
- 成交：100 笔订单、100 个不同用户，库存从 `100` 正确扣至 `0`。
- 分片：`hmdp_0.tb_voucher_order_0=46`，`hmdp_1.tb_voucher_order_0=54`。
- 结论：库存未超卖，没有重复成交用户，没有因失败线程继续下单。

244 个连接拒绝发生在约 20 毫秒的启动窗口内，是压测机或容器瞬时连接接收能力问题，不是库存判断失败；HTML 中 13.90% 的错误率包含了这部分连接错误。若要继续验证更极端的突发流量，应换一台压测机或提高被测服务的连接接收能力，而不是只看 JMeter 线程数。

## 注意

- 不要在 JMeter GUI 模式中运行 1000 线程，GUI 只用于打开和检查测试计划。
- 如果 Redis 被清空或重新准备了用户，需要重新导入当前 `users.csv`。
- 直接插入新券后要重启服务，让优惠券布隆过滤器重新初始化。
- 每轮测试使用独立的券和库存，测试结束后不要再修改该券的历史订单状态。
