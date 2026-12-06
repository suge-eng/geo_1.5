# GEO 上线与运维手册

面向内部系统的上线流程。目标是：**上线前有检查，发布时有顺序，出事后能回滚。**

---

## 一、上线前检查清单

逐项确认，全部通过才允许发布。

| # | 检查项 | 命令 / 验证方式 | 通过标准 |
|---|---|---|---|
| 1 | 依赖版本锁定 | `cd microservices && mvn -B validate` | Enforcer 通过，无 SNAPSHOT |
| 2 | 单元与集成测试 | `mvn -B verify` | 全部通过 |
| 3 | 前端构建 | `cd geo_vue && npm ci && npm run build` | 退出码 0 |
| 4 | 密钥外置 | 检查 `application.yml` | 无明文 Key、邮箱授权码 |
| 5 | 数据库备份 | `scripts\backup.ps1` | 生成非空 SQL 文件 |
| 6 | 建表脚本已执行 | `docker compose up -d flyway` | Flyway 迁移成功，表结构一致 |
| 7 | 健康检查可用 | 启动后访问 `/actuator/health` | 5 个服务均为 UP |
| 8 | 指标可抓取 | 访问 `/actuator/prometheus` | 返回指标文本 |
| 9 | 冒烟脚本通过 | `scripts\smoke-test.ps1` | 全部 OK |
| 10 | 回滚包保留 | 上一版本 jar / 镜像 | 可随时启动 |

---

## 二、发布流程

### 1. 发布前

```powershell
# 备份数据库
.\scripts\backup.ps1

# 构建全部服务
cd microservices
.\build-jars.ps1

# 前端构建
cd ..\geo_vue
npm ci
npm run build
```

### 2. 发布顺序

```
数据库变更 → MySQL / Redis / MinIO → 任务服务 8081 → 分析服务 8082
→ 文件服务 8083 → RPA 服务 8084 → 网关 8080
```

先发下游，最后发网关。网关是唯一入口，最后切换可以把不可用窗口压到最短。

启动：

```powershell
cd microservices
.\start-all.cmd
```

### 3. 发布后

```powershell
# 健康检查 + 任务池接口冒烟
.\scripts\smoke-test.ps1
```

观察 30–60 分钟，重点看：

- 5 个服务健康状态
- 任务池 PENDING / RUNNING 是否持续堆积
- 回调失败率、报告生成耗时
- 数据库连接池、JVM 内存

---

## 三、回滚流程

### 触发条件

满足任意一条即回滚：

- 核心接口连续 5 分钟错误率 > 5%
- 任务池 PENDING 持续增长且没有 worker 认领
- 报告生成大面积超时
- 数据库出现不可恢复的锁等待或连接池耗尽

### 回滚步骤

1. 停止 5 个服务：`microservices\stop-all.cmd`
2. 恢复上一版本 jar（发布前保留的 `target/*.jar` 或镜像）
3. 如果本次包含数据库变更，按变更脚本的逆序回退（见下方兼容规则）
4. 启动服务，执行 `scripts\smoke-test.ps1`
5. 记录回滚原因、影响范围、时间线

### 数据库变更兼容规则

- 加字段：先加可空字段 → 发代码 → 确认稳定后再加非空约束
- 删字段：先停用代码 → 观察一个版本 → 再删字段
- 改字段：新增字段 + 双写 → 迁移数据 → 切读 → 删旧字段

**禁止**：应用还没发版就先删字段或改字段类型。

---

## 四、备份与恢复

### 备份

```powershell
.\scripts\backup.ps1
# 产物：backups\geo_backend_yyyyMMdd_HHmmss.sql
```

建议频率：每天一次；发布前必须一次。

### 恢复演练

```powershell
.\scripts\restore.ps1 -File .\backups\geo_backend_20260101_030000.sql
```

恢复后必须执行冒烟脚本，确认表数量、任务数、报告数符合预期。

> 备份没有恢复过，等于没有备份。每月至少演练一次。

---

## 五、监控与告警

### 指标入口

| 服务 | 健康检查 | Prometheus 指标 |
|---|---|---|
| gateway | http://localhost:8080/actuator/health | http://localhost:8080/actuator/prometheus |
| task | http://localhost:8081/actuator/health | http://localhost:8081/actuator/prometheus |
| analysis | http://localhost:8082/actuator/health | http://localhost:8082/actuator/prometheus |
| file | http://localhost:8083/actuator/health | http://localhost:8083/actuator/prometheus |
| rpa | http://localhost:8084/actuator/health | http://localhost:8084/actuator/prometheus |

启动 Prometheus + Grafana：

```powershell
cd microservices
docker compose -f docker-compose.monitoring.yml up -d
```

- Prometheus：http://localhost:9090
- Grafana：http://localhost:3000（admin / admin，首次登录后修改）

### 建议告警规则

| 告警 | 阈值 | 含义 |
|---|---|---|
| 服务不可用 | `up == 0` 持续 1 分钟 | 进程挂了或端口不通 |
| 接口错误率高 | 5xx 比例 > 5% 持续 5 分钟 | 代码或依赖异常 |
| 任务堆积 | PENDING 数持续 10 分钟增长 | worker 不足或调度异常 |
| 报告生成慢 | P99 > 60 秒 | AI 调用或数据量异常 |
| 数据库连接池耗尽 | 活跃连接接近上限 | 慢查询或连接泄漏 |
| JVM 老年代高 | 使用率 > 85% 持续 10 分钟 | 内存泄漏风险 |

### 日志

每个请求带 `X-Request-Id`，日志格式包含 `[traceId]`：

```
2026-12-06 16:00:00.123 INFO  [a1b2c3d4e5f6] c.g.service.TaskService - 任务创建成功
```

排查时先拿 traceId 在 5 个服务日志里 grep，能串起一次完整调用。

---

## 六、常见故障处理

### 任务一直 PENDING，没有 worker 认领

1. 检查 `ai_account` 账号池是否为空或全部冷却
2. 检查 worker 进程是否在运行、`RPA_SERVICE_URL` 是否可达
3. 检查 `task` 父任务状态是否被暂停或取消
4. 查看 `/api/rpa/pool` 的按平台分布

### worker 心跳正常但任务不完成

大概率是验证码或页面弹窗卡住。查看 `task_result.started_at`，超过阈值会触发卡住邮件。人工处理验证码后 worker 会继续。

### 报告生成超时

1. 看结果数是否超过 `geo.report.async-threshold`
2. 看 AI 调用是否超时，确认降级是否生效
3. 看数据库慢查询，必要时给 `task_result(task_no, status)` 加索引

### 数据库连接池耗尽

1. 查慢查询：`SHOW FULL PROCESSLIST`
2. 检查是否有长事务（HTTP 调用放在事务里）
3. 临时调大 `spring.datasource.hikari.maximum-pool-size`，但根治要靠缩短事务

### Redis 不可用

- 缓存失效会降级查库，功能可用但变慢
- WebSocket 进度推送失效，前端轮询仍能拿到最终状态
- 账号池和租约都在 MySQL，不依赖 Redis，任务不会丢

---

## 七、变更记录模板

每次发布填写，放在 `docs/changes/` 下：

```markdown
# 2026-12-06 发布记录

## 变更内容
- 

## 影响范围
- 

## 数据库变更
- 有 / 无；脚本：

## 回滚方式
- 

## 验证结果
- 冒烟：
- 监控观察：
```

---

## 八、压测

目标：确认单机认领接口的吞吐和 P99，找出瓶颈（数据库锁、连接池、Tomcat 线程）。

### 1. 造数据

```powershell
Get-Content scripts\load-test\seed-claim-units.sql -Raw | docker exec -i geo4-mysql mysql -uroot -p123456 --default-character-set=utf8mb4 geo_backend
```

会创建 5000 个 PENDING 单元，任务号 `LOAD-TEST`。重复执行会先清理旧数据。

### 2. 运行 k6

本机安装 k6 后：

```powershell
k6 run scripts\load-test\claim.js
```

或用 Docker（Windows 下通过 host.docker.internal 访问宿主机）：

```powershell
docker run --rm -i -e BASE_URL=http://host.docker.internal:8084 grafana/k6 run - < scripts\load-test\claim.js
```

### 3. 看什么

- `http_req_duration` 的 p95 / p99
- `http_req_failed` 是否低于 1%
- `claimed_units` 是否接近 5000，说明既没有重复也没有丢失
- 数据库 `SHOW ENGINE INNODB STATUS` 是否出现大量锁等待
- 服务端 JVM 内存、Hikari 连接池、Tomcat 线程数

### 4. 压测后清理

```sql
DELETE FROM task_result WHERE task_no = 'LOAD-TEST';
DELETE FROM task WHERE task_no = 'LOAD-TEST';
```
