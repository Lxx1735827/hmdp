# hmdp-plus 模块依赖与职责

> 依据各模块 `pom.xml` 中的 Maven 直接依赖、`<modules>` 聚合关系，以及源码中的自动配置与核心类整理。  
> 图中箭头方向统一为：**使用者 -> 被依赖者**。

## 模块职责

| 模块 | 角色 | 主要职责 | 内部依赖 |
|---|---|---|---|
| `hmdp-core-service` | 可执行业务服务 | Spring Boot 启动入口、Controller/Service/Mapper、用户/店铺/博客/优惠券秒杀业务编排，并装配全部基础设施能力 | 业务框架与工具模块 |
| `hmdp-common` | 共享基础层 | 枚举、常量、异常、日期工具、Spring 上下文与环境工具 | 无 |
| `hmdp-sharding` | 分库分表基础设施 | 引入 ShardingSphere JDBC Core，提供 SnakeYAML `Representer` 兼容补丁；实际分片规则位于 `hmdp-core-service/src/main/resources/shardingsphere.yaml` | `hmdp-common` |
| `hmdp-id-generator-framework` | 分布式 ID 框架 | 通过 Redis + Lua 分配 workerId/dataCenterId，提供 Snowflake ID 生成器及自动配置 | `hmdp-common` |
| `hmdp-mq-framework` | Kafka 消息框架 | 定义消息信封、生产者和消费者基类，封装发送、批量发送、等待结果、DLQ、消费前后钩子 | `hmdp-common` |
| `hmdp-redis-tool-framework` | Redis 访问与限流框架 | 封装 `RedisCache`、Key 管理、滑动窗口/令牌桶限流、秒杀访问令牌 | `hmdp-common` |
| `hmdp-redisson-framework` | 分布式协调框架 | 基于 Redisson 提供分布式锁、重复执行限制、布隆过滤器、延迟队列 | `hmdp-common` |
| `hmdp-parameter` | 参数契约模块 | 集中定义跨层 DTO/VO，供核心服务及接口调用复用 | 无 |

## 上层模块依赖图

```mermaid
flowchart TB
    CORE["hmdp-core-service<br/>业务编排与运行入口"]

    SHARD["hmdp-sharding<br/>分库分表基础设施"]
    ID["hmdp-id-generator-framework<br/>分布式 ID"]
    MQ["hmdp-mq-framework<br/>Kafka 消息能力"]
    REDIS["hmdp-redis-tool-framework<br/>Redis 访问与限流"]
    REDISSON["hmdp-redisson-framework<br/>分布式协调"]
    PARAM["hmdp-parameter<br/>DTO / VO 契约"]

    COMMON["hmdp-common<br/>共享基础层"]

    CORE --> SHARD
    CORE --> ID
    CORE --> MQ
    CORE --> REDIS
    CORE --> REDISSON
    CORE --> PARAM

    SHARD --> COMMON
    ID --> COMMON
    MQ --> COMMON
    REDIS --> COMMON
    REDISSON --> COMMON
```

`hmdp-mq-framework`、`hmdp-redis-tool-framework`、`hmdp-redisson-framework` 是顶层聚合模块；其中 Redisson 还通过 `hmdp-redisson-service-framework` 进行二级聚合。运行时，`hmdp-core-service` 实际声明的是这些聚合模块下的叶子 artifact，因此上图表示能力归属，不是聚合 POM 各自作为运行时 jar 被直接引用。

## 实现级叶子模块依赖图

```mermaid
flowchart TB
    CORE["hmdp-core-service"]
    COMMON["hmdp-common"]
    SHARD["hmdp-sharding"]
    ID["hmdp-id-generator-framework"]
    PARAM["hmdp-parameter"]

    MQC["hmdp-mq-common-framework"]
    MQP["hmdp-mq-producer-framework"]
    MQCNS["hmdp-mq-consumer-framework"]

    RC["hmdp-redis-common-framework"]
    RF["hmdp-redis-framework"]
    RRL["hmdp-redis-rate-limit-framework"]

    RDC["hmdp-redisson-common-framework"]
    LOCK["hmdp-service-lock-framework"]
    BLOOM["hmdp-bloom-filter-framework"]
    REPEAT["hmdp-repeat-execute-limit-framework"]
    DELAY["hmdp-service-delay-queue-framework"]

    CORE --> SHARD
    CORE --> ID
    CORE --> PARAM
    CORE --> MQP
    CORE --> MQCNS
    CORE --> RF
    CORE --> RRL
    CORE --> LOCK
    CORE --> BLOOM
    CORE --> REPEAT
    CORE --> DELAY

    SHARD --> COMMON
    ID --> COMMON
    MQP --> MQC
    MQP --> COMMON
    MQCNS --> MQC
    MQCNS --> COMMON
    MQC --> COMMON
    RF --> RC
    RF --> COMMON
    RRL --> RF
    RRL --> COMMON
    RC --> COMMON
    LOCK --> RDC
    BLOOM --> RDC
    REPEAT --> RDC
    REPEAT --> LOCK
    DELAY --> RDC
    DELAY --> COMMON
    RDC --> COMMON
```

## 关键结论

1. **依赖方向清晰**：`hmdp-common` 位于最底层；业务框架只向下依赖公共层；`hmdp-core-service` 位于最上层，负责组装和业务编排。
2. **不存在 Maven 内部循环依赖**：各叶子模块的单向依赖均汇聚到 `hmdp-common`。
3. **聚合模块不等于运行时依赖**：顶层聚合 POM 及 Redisson 的二级聚合 POM 只负责组织子模块，核心服务引用的是具体叶子模块。
4. **`hmdp-sharding` 的边界容易误判**：它主要提供 ShardingSphere 接入与兼容补丁；真正的数据源、分片键和分片算法配置在核心服务的 `shardingsphere.yaml`。
5. **`hmdp-parameter` 是独立契约层**：它不依赖 `hmdp-common`，由业务服务单向引用。

## 依赖证据

- 根模块与聚合关系：`pom.xml`、`hmdp-mq-framework/pom.xml`、`hmdp-redis-tool-framework/pom.xml`、`hmdp-redisson-framework/pom.xml`
- 核心服务组装关系：`hmdp-core-service/pom.xml`
- 分片配置：`hmdp-core-service/src/main/resources/shardingsphere.yaml`
- 框架实现：各子模块的 `src/main/java` 与 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
