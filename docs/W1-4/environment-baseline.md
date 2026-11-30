# W1-4 环境基线记录

> 初始采集时间：2026-11-30 20:07:22 +08:00  
> 最近状态复查：2026-11-30 20:17:19 +08:00  
> 项目目录：`D:\codex\hmdp-plus`  
> 宿主机：`Carrie`  
> 记录范围：仅记录 W1-4 第一阶段的工具链、代码版本和基础设施基线，不包含前后端启动与业务冒烟。  
> 凭据说明：MySQL 和 Redis 的认证信息未写入本文档。

## 结论

**总体状态：通过。**

- 宿主机、JDK、Maven、Node、npm、Git 和本机 MySQL 已确认可用。
- MySQL 服务正在运行，`hmdp_0`、`hmdp_1` 两个数据库均存在，各有 23 张表。
- 虚拟机 `192.168.230.132` 可以 Ping 通，SSH 22 端口可达，Redis 6379 和 Kafka 9092 端口可达。
- Redis 实测版本为 `7.0.15`，运行模式为 `standalone`。
- 后端 8085 和前端 5173 当前均在运行。

> 状态说明：20:07 初次采集时 Redis/Kafka 端口不可达；20:17 复查时两者均已恢复。本文保留初始采集结果并记录复查后的实际状态。

## 宿主机

| 项目 | 实测值 |
|---|---|
| 操作系统 | Microsoft Windows 11 家庭版 中文版 |
| 系统版本 | `10.0.26300` |
| 构建号 | `26300` |
| CPU | AMD Ryzen 7 5800H with Radeon Graphics |
| 逻辑处理器 | 16 |
| 内存 | 13.86 GB |
| D 盘容量 | 274.71 GB |
| D 盘可用空间 | 136.96 GB |
| 时区 | China Standard Time（UTC+08:00） |

## 工具链与项目版本

| 项目 | 实测版本或配置 | 状态 |
|---|---|---|
| JDK | Oracle JDK `17.0.12` LTS | 通过 |
| `java` 路径 | `D:\javajdk17\bin\java.exe` | 通过 |
| Maven | Apache Maven `3.9.12` | 通过 |
| Maven 路径 | `D:\maven\apache-maven-3.9.12\bin\mvn.cmd` | 通过 |
| Node.js | `v26.13.1` | 通过 |
| npm | `11.20.0` | 通过 |
| Git | `2.47.1.windows.1` | 通过 |
| MySQL 客户端 | `8.0.38` | 通过 |
| 后端 Java 版本 | `17` | 通过 |
| Spring Boot | `3.5.4` | 已记录 |
| Vue | `3.5.13` | 已记录 |
| Vite | `6.2.4` | 已记录 |

### Java 环境变量

当前命令行中的 `java` 已正确解析到 JDK 17，但 `JAVA_HOME` 配置存在不一致：

- 当前进程的 `JAVA_HOME`：空。
- 用户级 `JAVA_HOME`：空。
- 系统级 `JAVA_HOME`：`%JAVA17_HOME%`，该值未展开为实际路径。

这不影响当前 PowerShell 中已经通过 `PATH` 解析到 JDK 17，但可能影响 IDE、脚本或后续以服务方式启动应用。建议后续统一设置为：

```text
JAVA_HOME=D:\javajdk17
```

## Git 基线

| 项目 | 实测值 |
|---|---|
| 分支 | `master` |
| 最新提交 | `8cc0d55bc42751cd5134b79239f27015f32ab236` |
| 短提交号 | `8cc0d55` |
| 提交时间 | `2026-11-29T21:37:09+08:00` |
| 提交标题 | `登录与秒杀链路解析` |
| 工作区 | 干净，无未提交改动 |

## MySQL

| 项目 | 实测值 |
|---|---|
| 地址 | `127.0.0.1:3306` |
| Windows 服务 | `MySQL`，状态 `Running`，启动类型 `Automatic` |
| 服务端版本 | `8.0.38 MySQL Community Server - GPL` |
| 连接测试 | `SELECT 1` 返回 `1` |
| 数据库 | `hmdp_0`、`hmdp_1` |
| 表数量 | `hmdp_0` 23 张；`hmdp_1` 23 张 |
| 数据源用户 | `root`，密码未记录 |

项目 JDBC 配置使用 ShardingSphere，逻辑入口为：

```text
jdbc:shardingsphere:classpath:shardingsphere.yaml
```

实际物理库为 `hmdp_0` 和 `hmdp_1`。

## Redis

| 项目 | 配置值或实测结果 |
|---|---|
| 地址 | `192.168.230.132:6379` |
| 数据库 | `0` |
| 密码 | 已配置，未记录 |
| TCP 连通性 | 成功 |
| Redis 版本 | `7.0.15` |
| 运行模式 | `standalone` |
| 服务端系统 | Linux 7.0.0-44-generic x86_64 |

已通过 `AUTH` 和 `INFO server` 确认 Redis 服务可用。

## Kafka

| 项目 | 配置值或实测结果 |
|---|---|
| Bootstrap Servers | `192.168.230.132:9092` |
| Producer ACK | `all` |
| Producer 幂等 | `enable.idempotence=true` |
| Consumer Group | `create_voucher_order` |
| TCP 连通性 | 成功 |
| Kafka Broker 版本 | 未验证 |
| 计划目标 | Kafka KRaft 集群（来自 W1-2 计划） |

当前可以访问 Broker，但宿主机没有 Kafka 命令行工具，且现有 SSH 客户端没有可用凭据，因此未获取 Broker 精确版本、Topic 和消费组信息。

## 端口与网络检查

| 目标 | 检查结果 | 说明       |
|---|---|----------|
| `127.0.0.1:3306` | 可达 | MySQL 正常 |
| `192.168.230.132` ICMP | 可达 | 虚拟机主机在线  |
| `192.168.230.132:22` | 可达 | SSH 服务在线 |
| `192.168.230.132:6379` | 可达 | 连通       |
| `192.168.230.132:9092` | 可达 | 连通       |
| `127.0.0.1:8085` | 监听中 | 后端 Java 进程 |
| `localhost:5173` | 可达 | 前端 Vite 页面返回 HTTP 200 |

前端 Vite 监听在 IPv6 地址 `::1:5173`，因此应使用 `http://localhost:5173/` 访问；使用 `http://127.0.0.1:5173/` 会连接失败。

## 应用配置基线

| 项目 | 配置值 |
|---|---|
| 后端端口 | `8085` |
| Spring 应用名 | `hmdp-plus` |
| Actuator 暴露端点 | `health`、`info`、`prometheus` |
| 前端开发端口 | Vite 默认 `5173` |
| 前端 API 代理 | `/api` -> `http://localhost:8085` |

## 后续待办

1. 修复 `JAVA_HOME` 未展开的问题，避免 IDE 或脚本使用错误 JDK。
2. 如需确认 Kafka 精确 Broker 版本，可在虚拟机执行 `kafka-broker-api-versions.sh`，或在宿主机安装 Kafka CLI。
3. 继续完成优惠券、秒杀和订单链路冒烟。

## 复现命令

以下命令用于复现本记录，认证信息使用占位符：

```powershell
java -version
mvn -version
node --version
npm --version
git --version
git -C D:\codex\hmdp-plus rev-parse HEAD
git -C D:\codex\hmdp-plus status --porcelain

$env:MYSQL_PWD='<password>'
mysql --protocol=TCP -h 127.0.0.1 -P 3306 -u root -N -B -e "SELECT VERSION(); SELECT 1;"
Remove-Item Env:MYSQL_PWD

Test-NetConnection 192.168.230.132 -Port 6379
Test-NetConnection 192.168.230.132 -Port 9092
```

Redis 和 Kafka 恢复后，继续采集：

```powershell
redis-cli -h 192.168.230.132 -p 6379 -a <password> INFO server
kafka-broker-api-versions.bat --bootstrap-server 192.168.230.132:9092
```
