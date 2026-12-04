# UV 统计实现分析（HyperLogLog）

> 分析对象：当前仓库中的 UV / HyperLogLog 相关代码
>
> 本文基于当前代码事实整理，不包含业务代码修改。

## 1. 核心结论

当前仓库对 UV 的直接实现只有一个测试方法：

```text
HmDianPingApplicationTests.testHyperLogLog()
```

它使用 Redis HyperLogLog 对 100 万个模拟用户 ID 做去重统计，验证核心 API 和预估结果。当前代码中没有 UV 的 Controller、Service、Redis Key 常量、生产写入入口、查询接口或前端调用。

因此，当前实现更准确的定位是：

```text
HyperLogLog API 验证
    !=
完整的业务 UV 统计链路
```

README 中“使用 HyperLogLog 完成海量去重统计”描述的是项目技术能力，不代表仓库当前已经具备可直接使用的 UV 业务功能。

## 2. 源码位置与现状

| 职责 | 当前源码 | 现状 |
|---|---|---|
| HyperLogLog 测试 | [HmDianPingApplicationTests.java](../../hmdp-core-service/src/test/java/org/javaup/HmDianPingApplicationTests.java#L97) | 存在 |
| Redis 客户端注入 | [HmDianPingApplicationTests.java](../../hmdp-core-service/src/test/java/org/javaup/HmDianPingApplicationTests.java#L40) | 使用 `StringRedisTemplate` |
| UV Controller | `hmdp-core-service/src/main/java/org/javaup/controller/` | 未发现 |
| UV Service | `hmdp-core-service/src/main/java/org/javaup/service/` | 未发现 |
| UV Redis Key 常量 | [RedisConstants.java](../../hmdp-core-service/src/main/java/org/javaup/utils/RedisConstants.java) | 未定义 |
| UV 前端接口 | `hmdp-vue3/src/api/` | 未发现 |
| 能力描述 | [README.md](../../README.md#L16) | 提到 HyperLogLog |

在控制器路由中也没有 `/uv`、`/unique-visitor` 或类似统计接口。

## 3. 当前测试的实现流程

当前方法位于测试类中，核心代码如下：

```java
@Test
void testHyperLogLog() {
    String[] values = new String[1000];
    int j = 0;
    for (int i = 0; i < 1000000; i++) {
        j = i % 1000;
        values[j] = "user_" + i;
        if (j == 999) {
            stringRedisTemplate.opsForHyperLogLog().add("hl2", values);
        }
    }
    Long count = stringRedisTemplate.opsForHyperLogLog().size("hl2");
    System.out.println("count = " + count);
}
```

执行步骤如下：

1. 注入 `StringRedisTemplate`。
2. 创建长度为 1000 的字符串数组，作为批量写入缓冲区。
3. 循环生成 `user_0` 到 `user_999999`，共 100 万个不同的模拟访客 ID。
4. 每凑满 1000 个 ID，调用一次 `opsForHyperLogLog().add("hl2", values)`。
5. 全部写入完成后，调用 `opsForHyperLogLog().size("hl2")` 执行近似基数统计。
6. 将结果打印到控制台。

对应 Redis 命令可以理解为：

```text
PFADD hl2 user_0 user_1 ... user_999
...
PFCOUNT hl2
```

如果逐个发送 100 万次 `PFADD`，会产生 100 万次网络往返。当前代码按 1000 个元素分批，只需要约 1000 次调用，显著减少网络开销。这个分批方式是测试中唯一位于业务层之上的优化。

## 4. 数据模型与运行特征

当前测试只使用一个固定 Key：

```text
key: hl2
member: user_0 ... user_999999
value type: Redis HyperLogLog
```

| 项目 | 当前行为 |
|---|---|
| 统计对象 | 测试代码生成的模拟用户 ID |
| 统计维度 | 单一总量，没有日期、商户、页面等维度 |
| 写入方式 | 每 1000 个 ID 批量 `PFADD` |
| 查询方式 | `PFCOUNT` |
| 查询结果 | 近似值，通过 `System.out` 输出 |
| 断言 | 无，只打印结果 |
| Key TTL | 无 |
| Key 清理 | 无 |
| 重复执行 | 复用同一个 `hl2`，结果不会因为重复写入同一批 ID 而增加 |
| 业务身份来源 | 无，未读取登录用户、Cookie、设备标识或 IP |

由于测试没有在开始时删除 `hl2`，也没有在结束时清理，执行后会持续留下测试数据。重复运行写入的是同一批 `user_i`，基数通常保持稳定，但测试之间没有隔离。

## 5. HyperLogLog 的工作机制

HyperLogLog 不保存每个访客 ID，而是把输入元素映射到固定数量的寄存器中，通过寄存器中前导零位数的分布估算集合基数。

Redis HyperLogLog 的主要特征如下：

| 特征 | 说明 |
|---|---|
| 数据结构 | 固定 16384 个寄存器 |
| 内存占用 | 稠密编码约 12 KB，另有一定键与对象开销 |
| 标准误差 | 约 0.81% |
| 写入 | `PFADD` |
| 查询 | `PFCOUNT` |
| 合并 | `PFMERGE` |
| 是否精确 | 否，返回近似基数 |
| 是否支持枚举成员 | 否 |
| 是否支持删除单个成员 | 否 |
| 重复写入 | 同一元素不会重复计数 |

如果把该误差理解为粗略的量级，100 万 UV 的估算值可能在 100 万上下浮动约 8100，但这只是误差量级说明，不是绝对值保证。

HyperLogLog 的优势是用固定内存统计超大基数。例如用 Set 保存 100 万个用户 ID，需要保存所有 ID 字符串，内存会随规模增长；HyperLogLog 仍只需要约 12 KB。

代价是无法取得具体有哪些访客，也无法对单个访客执行删除。需要访客明细、精确人数或原始用户列表时，不应使用 HyperLogLog。

## 6. 为什么当前代码不是完整 UV 链路

完整 UV 至少需要回答四个问题：

1. 谁算一个访客？
2. 在什么时间范围内去重？
3. 统计哪个业务维度？
4. 写入和查询分别由谁触发？

当前测试对上述问题的覆盖情况如下：

| 必要能力 | 当前实现 | 影响 |
|---|---|---|
| 访客身份 | 测试生成的 `user_i` | 没有真实身份解析 |
| 时间窗口 | 固定 Key，无日期 | 无法统计日 UV、周 UV、月 UV |
| 业务维度 | 单个 `hl2` | 无法区分全站、商户、页面等维度 |
| 请求入口 | 测试方法 | 真实请求不会产生 UV |
| 查询接口 | 控制台打印 | 业务系统无法读取结果 |
| Key 生命周期 | 无 TTL | 测试数据永久保留 |
| 结果校验 | 无断言 | CI 不会发现统计异常 |
| 时区口径 | 未定义 | 跨日边界不明确 |

因此，当前代码可以用于理解 `PFADD` 和 `PFCOUNT`，但不能直接作为生产 UV 功能使用。

## 7. 完整业务 UV 的推荐设计

以下为后续实现建议，不代表当前代码已经落地。

### 7.1 先确定 UV 口径

UV 必须先明确统计维度，否则“全站 UV”“商户 UV”和“页面 UV”可能被混在同一个 Key 中。

| 业务维度 | 推荐 Key 示例 | 说明 |
|---|---|---|
| 全站日 UV | `uv:site:{yyyyMMdd}` | 当天访问全站的去重访客数 |
| 商户日 UV | `uv:shop:{shopId}:{yyyyMMdd}` | 当天访问某个商户的去重访客数 |
| 页面日 UV | `uv:page:{pageId}:{yyyyMMdd}` | 当天访问某个页面的去重访客数 |

Key 应由统一常量或统计组件生成，避免在多个业务类中手写字符串。

### 7.2 确定访客身份

推荐的身份优先级如下：

1. 已登录用户：使用稳定的 `userId`，例如 `u:5`。
2. 未登录用户：使用服务端签发且稳定的访客 ID，例如 Cookie 中的 `visitorId`，格式为 `v:{id}`。
3. 无法获得稳定访客 ID 时，可以把 IP、User-Agent 等特征组合后做哈希，但这只能作为降级方案。

不应直接使用登录 Token 作为访客 ID，因为 Token 会刷新或过期；也不应只依赖 IP，因为 NAT、代理和移动网络会放大误差。

匿名访客登录后还会遇到身份合并问题。如果同一个用户先以 `v:abc` 访问，登录后又以 `u:5` 访问，HyperLogLog 会把两者算成两个访客。生产系统需要明确是否接受这种误差，或者设计匿名 ID 与用户 ID 的关联策略。

### 7.3 写入流程

一种全站日 UV 的参考链路如下：

```mermaid
flowchart LR
    A[HTTP 请求] --> B{是否已登录}
    B -->|是| C[取得 userId]
    B -->|否| D[取得稳定 visitorId]
    C --> E[生成当前日期]
    D --> E
    E --> F[拼接 uv:site:yyyyMMdd]
    F --> G[PFADD 访客标识]
    G --> H[继续原业务请求]
```

对应示例命令：

```text
PFADD uv:site:20261204 u:5
PFADD uv:site:20261204 v:3f9271c2
```

写入位置应根据口径确定：

- 全站 UV 可以放在统一 Filter 或统计组件中。
- 商户 UV 应放在商户详情有效访问的业务链路中。
- 页面 UV 应放在对应页面的埋点或后端接口中。

不能简单地把所有 Controller 请求都当成“商户访问”，因为登录、上传、订单等请求并不属于同一业务维度。

### 7.4 查询流程

查询当天 UV 时，直接对当天 Key 执行 `PFCOUNT`：

```java
String key = "uv:site:" + LocalDate.now(ZoneId.of("Asia/Shanghai"))
        .format(DateTimeFormatter.BASIC_ISO_DATE);
Long uv = stringRedisTemplate.opsForHyperLogLog().size(key);
```

空 Key 的 `PFCOUNT` 结果为 `0`。

当前项目使用 `LocalDateTime.now()` 时依赖 JVM 默认时区。生产 UV 应显式指定时区，避免多实例部署在不同时区或系统时区变化后，跨日统计口径不一致。

### 7.5 Key 生命周期

UV Key 不应无限保留。至少需要根据查询周期和归档策略设置 TTL。

| 数据 | 建议保留期示例 | 原因 |
|---|---:|---|
| 日 UV | 35 天或更长 | 支撑近期查询和月合并 |
| 周 UV | 跟随报表需求 | 可由日 UV 合并生成 |
| 月 UV | 跟随报表和审计需求 | 可由日 UV 合并生成 |

TTL 设置必须在首次 `PFADD` 后执行，或者由统一统计组件负责。HyperLogLog Key 不能在写入前单独存在，因此需要处理首次创建和过期续期。

## 8. 多周期统计

日 UV、周 UV、月 UV 不能通过简单相加得到。

例如：

```text
周一 UV = 100
周二 UV = 120
```

如果两天的 20 个访客重复，周 UV 可能是 200，而不是 220。正确方式是合并每天 HyperLogLog 的寄存器：

```text
PFMERGE uv:site:2026W49 uv:site:20261130 uv:site:20261201 ...
PFCOUNT uv:site:2026W49
```

`PFMERGE` 计算的是 HyperLogLog 集合的并集，因此可以正确处理跨天重复访客，但最终结果仍然是近似值。

如果后续使用 Redis Cluster，多 Key 的 `PFCOUNT` 和 `PFMERGE` 通常要求相关 Key 位于同一个 Hash Slot。可以使用 Hash Tag 固定槽位，但也要避免所有高流量统计 Key 集中到同一个节点。

## 9. 与 Set、BitMap 的取舍

| 方案 | 是否精确 | 内存 | 能否枚举成员 | 适用场景 |
|---|---|---|---|---|
| HyperLogLog | 否，约 0.81% 误差 | 固定约 12 KB/Key | 否 | 海量 UV 趋势和报表 |
| Set | 是 | 随成员数增长 | 能 | 小集合、需要明细 |
| BitMap | 是，但要求 ID 可映射为稳定 offset | 取决于最大 offset | 可结合位运算分析 | ID 连续或可压缩、需要精确去重 |

当前项目的目标是“海量去重统计”而不是访客明细，因此 HyperLogLog 方向合理。但如果业务要求精确人数、用户名单、按用户删除或审计对账，就需要改用其他数据结构或增加明细存储。

## 10. 当前实现的主要风险

| 风险 | 说明 |
|---|---|
| 能力描述大于实际实现 | README 写了 UV 统计，但源码只有测试示例 |
| 测试数据污染 | `hl2` 没有删除，也没有 TTL |
| 没有真实身份 | 测试使用合成 ID，无法反映登录、匿名和身份合并问题 |
| 没有时间维度 | 固定 Key 不能表示日、周、月 UV |
| 没有结果断言 | 只打印结果，CI 不会判断误差是否可接受 |
| 没有业务可观测性 | 没有接口、日志指标或报表 |
| 没有失败策略 | 未定义 Redis 异常时 UV 是丢弃、重试还是降级 |

## 11. 建议补充的验证用例

如果后续实现完整业务 UV，至少应覆盖以下场景：

| 用例 | 操作 | 预期 |
|---|---|---|
| 同一访客重复访问 | 同一 ID 写入 100 次 | 只计为一个访客 |
| 大量不同访客 | 写入 100 万个不同 ID | 估算误差在约定阈值内 |
| 跨日访问 | 23:59 和 00:01 各写入一次 | 落入不同日 Key |
| 空数据查询 | 查询不存在的日期 | 返回 `0` |
| 周期合并 | 合并两天存在交集的访客 | 结果接近并集真实基数 |
| 匿名访问 | 未登录但带稳定访客 ID | 能正常计入 |
| 匿名后登录 | 同一浏览器先匿名后登录 | 明确是否符合预期口径 |
| Key 过期 | 写入后等待或检查 TTL | 按配置过期 |
| Redis 异常 | 模拟连接失败 | 有明确降级、重试或指标 |

测试不能简单断言 `PFCOUNT == 1000000`。应使用精确 Set 或预先计算的数据作为对照，并按 HyperLogLog 的标准误差留出容差，例如绝对相对误差小于 `1%` 或业务约定的阈值。

## 12. 结论

当前 UV 的实现逻辑是一个测试级 HyperLogLog 示例：

```text
生成 100 万个模拟用户
  -> 每 1000 个批量 PFADD 到固定 Key hl2
  -> PFCOUNT 得到近似基数
  -> 打印结果
```

该实现验证了 HyperLogLog 的批量写入和近似去重能力，但没有接入真实访客身份、时间窗口、业务维度、统计接口和生命周期管理，不能视为完整业务 UV。

如果要把当前能力落地为生产 UV，最小闭环是：

```text
稳定访客身份
  + 明确的统计维度
  + 按日分 Key
  + PFADD 写入
  + PFCOUNT 查询
  + PFMERGE 生成周期统计
  + TTL 与异常策略
  + 带误差容量的测试
```
