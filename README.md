# GEO · 生成式引擎优化品牌分析系统

面向品牌方的 AI 搜索曝光监测平台。系统自动向主流 AI 助手批量提问，采集回答与引用来源，统计品牌在生成式回答中的**提及率、排名、情感倾向和信源结构**，并生成可回溯的分析报告。

> Generative Engine Optimization：当用户越来越依赖 AI 问答获取信息，品牌需要知道自己在 AI 回答里"有没有被提到、排第几、口碑如何"。

---

## 目录

- [项目背景](#项目背景)
- [功能特性](#功能特性)
- [系统架构](#系统架构)
- [技术栈](#技术栈)
- [核心设计](#核心设计)
- [快速开始](#快速开始)
- [配置说明](#配置说明)
- [目录结构](#目录结构)
- [接口文档](#接口文档)
- [常见问题](#常见问题)
- [免责声明](#免责声明)

---

## 项目背景

传统 SEO 工具监测的是搜索引擎结果页，覆盖不到生成式 AI 的回答。本系统解决三个问题：

1. **有没有被提及**：品牌是否出现在 AI 的回答中，出现了多少次。
2. **排在第几**：在 AI 推荐列表里的位置，是否被首个推荐。
3. **口碑与来源**：AI 对品牌的评价是正面还是负面，回答引用了哪些网站。

## 功能特性

| 能力 | 说明 |
|---|---|
| 多平台采集 | 豆包（含 APP 版）、DeepSeek、通义千问、腾讯元宝、Kimi、文心一言 |
| 任务池调度 | 「问题 × 平台」拆为最小执行单元，多 worker 并发认领，支持多机水平扩展 |
| 实时进度 | Redis Pub/Sub + WebSocket 推送，替代前端轮询 |
| 品牌指标 | 提及率、首位率、前三率、前五率、自然推荐率、竞品对比 |
| 情感分析 | 词典 + 权重 + 否定词反转 + 转折词加权，输出正面/中性/负面占比 |
| 信源结构 | 引用 URL 归并主域名，按官网/行业媒体/电商/内容平台/其他五类统计 |
| 分析报告 | 指标组、图表、排名、对比表、关键词云、AI 总结，支持历史版本回溯 |
| 周期任务 | 单次、每日、每周自动执行，重启后自动恢复调度 |
| 账号池 | 账号原子绑定、使用轮换、失败冷却、离线清扫 |
| 卡住告警 | 单元长时间 RUNNING 自动发邮件通知人工处理验证码 |
| 内容管理 | 项目管理、意图库、关键词库、问题 Excel 批量导入 |

## 系统架构

```mermaid
flowchart TB
    Browser["浏览器 · Vue3 + ECharts"]
    Gateway["geo-gateway :8080<br/>统一代理 · 静态页 · WebSocket"]
    Task["geo-task-service :8081<br/>任务生命周期 · 调度 · 进度"]
    Analysis["geo-analysis-service :8082<br/>报告 · 指标 · 情感 · 信源"]
    File["geo-file-service :8083<br/>MinIO 代理"]
    Rpa["geo-rpa-service :8084<br/>认领 · 心跳 · 回调 · 账号池"]
    Worker["Python Worker ×7<br/>Playwright + 账号池"]
    DB[("MySQL 8")]
    Redis[("Redis 7")]
    MinIO[("MinIO")]
    AI["豆包 / DeepSeek / 千问<br/>元宝 / Kimi / 文心"]

    Browser -->|"HTTP /api/**"| Gateway
    Gateway <-->|"WebSocket 进度"| Browser
    Gateway --> Task
    Gateway --> Analysis
    Gateway --> File
    Gateway --> Rpa
    Task --> DB
    Analysis --> DB
    Rpa --> DB
    Analysis <--> Redis
    Task <--> Redis
    Gateway <-->|"Pub/Sub 订阅"| Redis
    File --> MinIO
    Worker -->|"认领 / 心跳 / 回调"| Rpa
    Worker --> AI
```

### 服务划分

| 模块 | 端口 | 职责 |
|---|---|---|
| `geo-gateway` | 8080 | 对外唯一入口，按路径前缀反向代理；托管前端静态页；WebSocket 推送 |
| `geo-task-service` | 8081 | 任务创建/提交/暂停/重试/删除，拆执行单元，周期调度，排名计算 |
| `geo-analysis-service` | 8082 | 报告生成（同步/异步）、品牌指标、情感分析、信源结构、舆情报告 |
| `geo-file-service` | 8083 | MinIO 文件代理，截图与附件上传下载 |
| `geo-rpa-service` | 8084 | worker 认领/心跳/中止、结果回调、账号池、卡住巡检 |
| `geo-common` | — | 实体、DTO、枚举、Mapper、统一返回与异常处理 |

### 一次任务的链路

```
创建任务 → 提交 → 拆单元（问题 × 平台）写入任务池
        → worker 认领（SKIP LOCKED）→ Playwright 提问、截图
        → 回调结果 + 上传截图 → 进度聚合 → WebSocket 推送
        → 全部终态 → 生成报告 → 缓存最新版 + 历史快照
```

## 技术栈

| 层次 | 技术 |
|---|---|
| 后端 | Java 17、Spring Boot 3.2、MyBatis-Plus 3.5、Maven 多模块 |
| 数据库 | MySQL 8（InnoDB、`FOR UPDATE SKIP LOCKED`） |
| 缓存 / 消息 | Redis 7（缓存、Pub/Sub） |
| 对象存储 | MinIO |
| 接口文档 | Knife4j（SpringDoc OpenAPI 3） |
| 采集端 | Python 3、Playwright（Edge）、Requests |
| 前端 | Vue 3、TypeScript、Vite 5、Pinia、Element Plus、ECharts |
| 部署 | Docker Compose、Windows 启动脚本 |

## 核心设计

### 1. 任务池与租约

任务提交后拆成「1 问题 × 1 平台 = 1 个执行单元」写入 `task_result`。worker 通过 HTTP 主动认领：

```sql
SELECT tr.* FROM task_result tr
JOIN task t ON t.id = tr.task_id
WHERE tr.ai_platform = #{platform} AND tr.status = 'PENDING'
  AND t.status NOT IN ('PENDING', 'PAUSED', 'CANCELLED')
ORDER BY tr.id ASC
LIMIT 1
FOR UPDATE SKIP LOCKED
```

- **原子认领**：`SKIP LOCKED` 让并发 worker 各取不同行，不重复、不等待、无全局锁。
- **租约机制**：认领时写 `lease_expires_at`，worker 定时心跳续约；租约过期由定时任务回收回池，worker 宕机不会永久占住任务。
- **双重保险**：标记 RUNNING 时附带 `WHERE status = 'PENDING'`，防止极端并发下重复标记。

### 2. 账号池

- 先取少量空闲账号，再用 `UPDATE ... WHERE id = ? AND worker_id IS NULL` 原子绑定，按影响行数判断是否抢到。
- 一个账号连续跑 `BATCH_SIZE`（默认 10）个问题后释放；失败达阈值自动冷却（默认 5 分钟）。
- 定时清扫：账号被占用超时且该 worker 已无运行中单元时自动释放，避免关机导致账号被长期占用。

### 3. 实时进度

各服务把进度发布到 Redis 频道 `geo:ws:progress:{taskNo}`，网关用 `PatternTopic("geo:ws:progress:*")` 订阅，再按 `taskNo` 找到本机的 WebSocket 会话广播。多个浏览器可同时关注同一任务。

### 4. 报告生成

- 结果数小于阈值（默认 100）同步生成，直接返回；超过阈值走 `@Async` 线程池，前端通过 WebSocket 或轮询获取进度。
- 品牌指标优先用文本规则计算；AI 仅用于批量排名、情感校准、关键词提取，**超时或失败自动降级为规则计算**，保证报告一定能产出。
- 报告同时写 `task.report_json`（最新一份）与 `task_report`（历史快照），支持版本回溯。

### 5. 采集端

- 各平台一套 Playwright 脚本，独立进程运行，通过 HTTP 与后端通信。
- 登录态由账号池下发（`storage_state` JSON），跨机器可复用，无需每台机器重新扫码。
- 豆包虚拟滚动列表通过「DOM 克隆到新容器再截图」获取完整长图；正文、思考过程、引用来源分开解析。
- 检测到验证码时暂停等待人工处理，同时后端按 RUNNING 超时发送提醒邮件。

## 快速开始

### 环境要求

| 依赖 | 版本 |
|---|---|
| JDK | 17+ |
| Maven | 3.8+ |
| Node.js | 18+ |
| Python | 3.10+ |
| Docker | 可选，用于中间件 |
| Microsoft Edge | 采集脚本使用 `channel="msedge"` |

### 1. 启动中间件与数据库迁移

```bash
cd microservices
docker compose up -d mysql redis minio flyway
```

| 服务 | 宿主机端口 | 说明 |
|---|---|---|
| MySQL | 3308 | 库名 `geo_backend`，应用账号 `geo/geo123` |
| Redis | 6381 | 密码 `123456` |
| MinIO | 9003 / 9004 | API / 控制台 |
| Flyway | — | 一次性容器，按 `db/migration/V*.sql` 建表 |

> `docker-compose.yml` 中的 RabbitMQ 为历史遗留，当前版本的任务派发已改为 HTTP 拉模式，可以不启动。

> 已有数据库无需重复建表：Flyway 会自动 baseline。如果数据库是旧版本，先执行 `geo-rpa-service/src/main/resources/db/schema_patch_*.sql` 补齐字段。

### 2. 构建并启动后端

Windows 一键启动：

```powershell
cd microservices
.\build-jars.ps1
.\start-all.cmd
```

手动方式：

```bash
cd microservices
mvn -pl geo-common -am -DskipTests install
mvn -DskipTests package

java -jar geo-task-service/target/geo-task-service.jar
java -jar geo-analysis-service/target/geo-analysis-service.jar
java -jar geo-file-service/target/geo-file-service.jar
java -jar geo-rpa-service/target/geo-rpa-service.jar
java -jar geo-gateway/target/geo-gateway.jar
```

启动完成后访问：**http://localhost:8080**

停止服务：`microservices\stop-all.cmd`

### 3. 启动前端（开发模式）

```bash
cd geo_vue
npm install
npm run dev
```

访问 http://localhost:5173 ，Vite 已将 `/api` 代理到网关 8080。

生产构建：`npm run build`，产物在 `geo_vue/dist`。

### 4. 启动采集 worker

```bash
python -m pip install playwright requests
```

首次登录账号（示例：登录豆包的第 23 号账号，扫码/输入完成后回终端按 Enter）：

```bash
python login_profile.py doubao 23
```

启动对应平台的 worker：

```bash
python doubao.py
python deepseek.py
python kimi.py
python qianwen.py
python wenxin.py
python yuanbao.py
```

worker 标识默认取主机名，可通过环境变量覆盖：

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `RPA_SERVICE_URL` | `http://localhost:8084` | RPA 服务地址 |
| `BACKEND_BASE_URL` | `http://localhost:8080` | 网关地址（截图与回调） |
| `BATCH_SIZE` | `10` | 单账号连续执行多少个单元后换号 |
| `HEARTBEAT_INTERVAL` | `60` | 心跳间隔（秒），需远小于租约时长 |
| `CLAIM_IDLE_SLEEP` | `5` | 无任务时的空转间隔（秒） |

## 配置说明

各服务的配置位于 `microservices/<service>/src/main/resources/application.yml`，支持通过环境变量覆盖。

**AI 能力（关键词拓展、报告增强、信源补分类）需要配置兼容 OpenAI 协议的接口：**

| 环境变量 | 说明 |
|---|---|
| `GEO_AI_API_KEY` | 大模型 API Key（必填，禁止写入仓库） |
| `GEO_AI_API_ENDPOINT` | 接口地址，默认阿里云百炼 DashScope 兼容模式 |
| `GEO_AI_MODEL` | 模型名称 |
| `GEO_AI_ENABLED` | 是否启用 AI 增强，`false` 时全部走规则计算 |

**卡住通知邮件（可选，`geo.rpa.notify.enabled=true` 时需要）：**

| 环境变量 | 说明 |
|---|---|
| `GEO_MAIL_USERNAME` | SMTP 登录账号 |
| `GEO_MAIL_PASSWORD` | SMTP 授权码（不是邮箱登录密码） |
| `GEO_MAIL_TO` | 告警收件人，多个用逗号分隔 |

> **安全提示**：请使用环境变量或配置中心注入密钥，不要提交到 Git。若不慎提交，请立即在服务商控制台撤销并清理历史记录。

其他可调参数：

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `geo.task.timeout.timeout-minutes` | 720 | 任务整体超时 |
| `geo.rpa.worker.lease-seconds` | 1200 | 单元租约时长 |
| `geo.rpa.notify.stuck-minutes` | 5 | 判定卡住的阈值 |
| `geo.report.async-threshold` | 100 | 报告转异步的结果数阈值 |

## 目录结构

```
geo_1.5/
├── geo_vue/                    Vue3 前端（Vite + TS + Element Plus + ECharts）
├── microservices/              Spring Boot 多模块后端
│   ├── geo-common/             公共实体、DTO、枚举、Mapper
│   ├── geo-gateway/            网关（代理 + 静态页 + WebSocket）
│   ├── geo-task-service/       任务服务
│   ├── geo-analysis-service/   分析服务
│   ├── geo-file-service/       文件服务
│   ├── geo-rpa-service/        RPA 调度服务
│   ├── docker-compose.yml      中间件编排
│   ├── build-jars.ps1          一键打包
│   └── start-all.cmd           一键启动
├── doubao.py                   豆包采集脚本
├── doubaoapp.py                豆包 APP 采集脚本
├── deepseek.py                 DeepSeek 采集脚本
├── kimi.py                     Kimi 采集脚本
├── qianwen.py                  通义千问采集脚本
├── wenxin.py                   文心一言采集脚本
├── yuanbao.py                  腾讯元宝采集脚本
├── worker_lib.py               采集端公共运行时（认领/心跳/回调/账号池）
├── login_profile.py            账号登录与登录态上传
└── _check_device.py            环境自检
```

## 接口文档

各服务集成 Knife4j，启动后访问：

- 任务服务：http://localhost:8081/doc.html
- 分析服务：http://localhost:8082/doc.html
- 文件服务：http://localhost:8083/doc.html
- RPA 服务：http://localhost:8084/doc.html

对外请求统一走网关 `http://localhost:8080/api/**`。

## 质量与运维

| 能力 | 命令 / 文件 |
|---|---|
| 构建环境校验 | `mvn -B validate`（Enforcer：JDK 17+、禁止 SNAPSHOT） |
| 后端测试 | `mvn -B verify`（单元测试 + Testcontainers 集成测试，需要 Docker 运行） |
| 前端类型检查与构建 | `cd geo_vue && npm run build` |
| CI | `.github/workflows/ci.yml`（构建、测试、Trivy 依赖扫描） |
| 数据库迁移 | `docker compose up -d flyway`，脚本在 `db/migration` |
| 健康检查 | `http://localhost:808x/actuator/health` |
| Prometheus 指标 | `http://localhost:808x/actuator/prometheus` |
| 监控栈 | `docker compose -f docker-compose.monitoring.yml up -d` |
| 备份 / 恢复 / 冒烟 | `scripts/backup.ps1`、`restore.ps1`、`smoke-test.ps1` |
| 上线与回滚手册 | [docs/runbook.md](docs/runbook.md) |

## 常见问题

**Q：8080 打不开？**
等待 30–60 秒让 Spring 应用完成启动；用 `netstat -ano | findstr :808` 确认 5 个端口都在监听。

**Q：worker 一直借不到账号？**
账号池为空或账号都在冷却。先用 `login_profile.py` 登录并上传账号，或在数据库 `ai_account` 表中确认账号状态。

**Q：采集时停在验证码页面？**
这是平台风控。人工在浏览器完成验证后脚本会继续；开启 `geo.rpa.notify.enabled` 可收到卡住提醒邮件。

**Q：报告生成很慢或接口超时？**
结果数超过阈值会自动转异步。可查看进度接口，或调大 `geo.report.async-threshold` 的反向配置（降低阈值让更多任务走异步）。

**Q：Docker 拉不到镜像？**
配置国内镜像源，或本地安装 MySQL / Redis / MinIO 后修改各服务 `application.yml` 的连接地址。

## 免责声明

本项目仅用于学习与技术研究。采集行为应遵守各 AI 平台的服务条款，控制请求频率，不得用于商业爬取、批量注册、侵犯隐私或其他违法用途。使用产生的后果由使用者自行承担。

## License

本项目暂未声明开源许可证，默认保留所有权利。如需引用、转载或商用，请先联系作者。
