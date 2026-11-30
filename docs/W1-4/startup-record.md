# W1-4 前后端启动记录

> 记录时间：2026-11-30 20:17  
> 记录范围：后端启动、前端启动和三个 Actuator 启动检查。  
> 验证方式：用户确认应用已启动，并结合当前进程、端口、HTTP 响应和原始指标文件复核。

## 完成结论

| 任务 | 状态 | 复核结果 |
|---|---|---|
| 启动后端 | 已完成 | `java.exe` 监听 `8085`，PID `9892` |
| 启动前端 | 已完成 | `node.exe` 运行 Vite，监听 `::1:5173`，PID `25492` |
| 后端健康检查 | 已完成 | `/actuator/health` 返回 HTTP 200，状态 `UP` |
| 后端信息检查 | 已完成 | `/actuator/info` 返回 HTTP 200 |
| Prometheus 指标检查 | 已完成 | `/actuator/prometheus` 返回 HTTP 200 |

## 后端

| 项目 | 实测值 |
|---|---|
| 启动入口 | `org.javaup.HmDianPingApplication` |
| 启动方式 | IntelliJ IDEA |
| Java 进程 | `D:\javajdk17\bin\java.exe` |
| PID | `9892` |
| 进程启动时间 | `2026-11-30 20:10:03` |
| 监听地址 | `[::]:8085` |
| 访问地址 | `http://127.0.0.1:8085` |
| 当前状态 | 正在运行 |
| 运行日志 | `logs/core-service/log.log` |
| 错误日志 | `logs/core-service/log-error.log` |

后端启动命令中包含 Redis/Kafka 连接参数和认证参数，为避免泄露凭据，不在本文中记录完整命令行。

## 前端

| 项目 | 实测值 |
|---|---|
| 进程 | `D:\node\node.exe` |
| PID | `25492` |
| 进程启动时间 | `2026-11-30 20:09:01` |
| 启动命令 | `npm run dev`，实际运行 `node_modules/.bin/vite` |
| 监听地址 | `::1:5173` |
| 访问地址 | `http://localhost:5173/` |
| HTTP 状态 | `200` |
| 页面检查 | 返回 Vue/Vite 入口页面，包含 `/@vite/client` |
| 当前状态 | 正在运行 |

前端只监听 IPv6 回环地址，必须使用 `localhost` 或 `[::1]` 访问。当前 `http://127.0.0.1:5173/` 不可达。

## Actuator 检查

| 检查项 | URL | HTTP 状态 | 响应摘要 | 原始文件 |
|---|---|---|---|---|
| 健康检查 | `/actuator/health` | 200 | `{"status":"UP"}` | `metrics/health.json` |
| 信息服务 | `/actuator/info` | 200 | `{}` | `metrics/info.json` |
| Prometheus | `/actuator/prometheus` | 200 | Prometheus 文本指标，141325 字节 | `metrics/prometheus-before.txt` |

`/actuator/info` 当前返回空 JSON，说明端点已开放但项目没有配置 `info` 元数据。这不是启动失败。

### 初始指标摘要

Prometheus 原始快照于 `2026-11-30 20:15:55` 采集：

| 指标 | 值 |
|---|---|
| 应用就绪时间 | `application_ready_time_seconds 15.85` |
| 进程运行时间 | `process_uptime_seconds 352.305` |
| G1 Eden 使用量 | `15728640` bytes |
| G1 Old Gen 使用量 | `86479872` bytes |
| G1 Survivor 使用量 | `975856` bytes |

以上数值仅作为 W1-4 初始观测快照，不作为性能通过标准。

## 证据文件

```text
docs/W1-4/
  startup-record.md
  metrics/
    health.json
    info.json
    prometheus-before.txt
    frontend-index.html
```

后端日志位于项目原有目录：

```text
logs/core-service/log.log
logs/core-service/log-error.log
```
