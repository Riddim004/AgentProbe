# AgentProbe

[![CI](https://github.com/Riddim004/AgentProbe/actions/workflows/ci.yml/badge.svg)](https://github.com/Riddim004/AgentProbe/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**一个会先实测、再下结论的 MySQL 慢查询诊断 Agent。**

AgentProbe 用显式状态机 `PLAN → ACT → REFLECT → FINAL` 驱动只读探查、索引验证和最终回答。候选索引会被建在一次性沙箱库里，实测前后延迟，并用 `EXPLAIN` / `EXPLAIN ANALYZE` 记录执行计划；完成策略会阻止"没有测量证据的推荐"进入最终答案。运行状态逐步 checkpoint 到 MySQL，进程崩溃后可以从最后一个已提交步骤恢复。

[English README](README.md) · [架构](docs/ARCHITECTURE.md) · [评测](docs/EVALUATION.md) · [安全](docs/SECURITY.md) · [设计 FAQ](docs/FAQ.md)

![控制台首页](docs/screenshots/dashboard.png)

## 它解决什么问题

让大模型说一句"给 user_id 加索引"很容易，难的是回答：

- MySQL 真的会选这个索引吗？
- 加索引之后到底快了多少？
- 如果 Agent 执行到第 10 步时进程被杀掉，恢复后会不会重复建索引、重复执行工具？

AgentProbe 把这些问题当作工程问题处理：

- **可恢复执行**：run、消息和每一步都写入 MySQL；Redis 租约保证同一时刻只有一个 worker；恢复调度器扫描过期租约并从断点继续。
- **工具幂等**：`sha256(runId | tool | 规范化参数)` 在 `tool_call` 表唯一。恢复后重复发起的工具调用直接返回已存结果，不会产生第二次副作用。
- **证据优先**：`INDEX` / `BOTH` 推荐必须对应一次成功的 `validate_index`，且测到的加速达到阈值；`REWRITE` 必须真的 benchmark 过改写后的 SQL。
- **一次性沙箱**：生产库只读；DDL 和计时只发生在 `agent_sandbox_*` 数据库，执行完即删除。
- **回归门禁**：20 例慢查询评测会创建真实 run，用确定性检查加 LLM judge 打分，并与 baseline 比较 pass rate。

没有引入 LangChain / LangGraph / 向量数据库。运行时只有几百行 Java，目的是让每个失败边界都能被检查。

## 崩溃恢复

![崩溃恢复后的完整 trace](docs/screenshots/run-final.png)

上图是一次真实实验：run 在第 4 步被人为注入崩溃，恢复调度器在约 5 秒内从断点继续，最终在第 15 步完成。步骤号连续、无重复工具调用，页面通知栏记录了恢复点。

```mermaid
stateDiagram-v2
    [*] --> PLAN
    PLAN --> ACT: 产生工具调用
    PLAN --> REFLECT: 直接回答
    ACT --> REFLECT: 追加观察结果
    REFLECT --> PLAN: 修复 / 继续
    REFLECT --> FINAL: 完成策略通过
    FINAL --> [*]
```

每一步的 run 更新和 step 插入在同一个事务里：

```text
BEGIN
  INSERT agent_step(run_id, step_no, state, ...)
  UPDATE agent_run SET state = ?, step_no = ?, messages_json = ?, ... WHERE id = ? AND version = ?
COMMIT
```

`agent_step` 有唯一键 `(run_id, step_no)`，`agent_run` 使用乐观锁，恢复任务无法把同一个 run 分叉成两段历史。

## 架构

![AgentProbe 架构](docs/architecture.png)

运行时、checkpoint、沙箱和评测器是边界清晰的独立组件。完整数据模型和失败语义见 [ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 评测结果

评测集包含 20 个慢查询 case，数据规模约 127 万行。每个 case 校验修复类型、golden index、实测加速和 1–5 分 rubric；"没有测量"直接判失败。

| 指标 | v1 baseline | v2 evidence-first |
|---|---|---|
| 通过 | **17 / 20（85.0%）** | **17 / 20（85.0%）** |
| 平均实测加速 | 62.7x | **79.8x** |
| Golden index 命中率 | **90.0%** | **90.0%** |
| 平均 judge 分数 | **4.60 / 5** | 4.55 / 5 |
| 平均步数 | **13.00** | 13.45 |
| 20 case 估算成本 | **$1.179875** | $1.26766 |

两个 prompt 的通过率和 golden index 命中率完全相同。v2 多花约 7% 的成本、平均多 0.45 步；平均加速更高主要来自少数 case 的不同索引选择，而不是多通过了 case。这是一个有价值的负结果：**真正让答案变得可验证的是运行时的证据策略，而不是 prompt 的长度。**

早期一次 v1 评测只有 16/20，因为打分器要求 golden index 精确匹配，拒绝了合法的覆盖索引 `(status, id)`。现在打分器允许尾部覆盖列（并有单元测试），上面的 baseline 是修复后重跑的；旧评测仍保留在演示库中，原因记录在 [EVALUATION.md](docs/EVALUATION.md)。

三个失败 case 没有被隐藏：

- `orders-deep-pagination`：改写只测到 1.66x，低于 5x 阈值。
- `orders-year-function` / `orders-amount-expression`：`BOTH`（改写 + 索引）在 18 步预算内没有完成。

v1 也失败同样的三个 case（改写为 1.78x），说明 prompt 版本并没有改变哪些问题真正困难。这些失败恰好说明"看起来合理"和"测过"之间的差距。回归门禁默认在 pass rate 相对 baseline 下降超过 5 个百分点时失败，避免用降低阈值的方式让结果好看。

![评测详情](docs/screenshots/eval.png)

## 安全边界

模型输出被视为不可信输入，SQL 与 DDL 都要经过工具层校验：

- `SqlGuard` 基于 Druid MySQL AST：只允许单条 `SELECT`、表名白名单、禁止 schema 限定名、CTE、可执行注释、`INTO OUTFILE`、锁子句和副作用函数。
- `DdlGuard` 只接受简单 `CREATE INDEX` / `ALTER TABLE ... ADD INDEX`，校验列存在，并限制索引与列的数量。
- `agent_ro` 只有 `shop.*` 的 `SELECT, SHOW VIEW`；sandbox 用户只能管理 `agent_sandbox_%`。

`DELETE`、`mysql.user`、`SLEEP`、`FOR UPDATE`、`INTO OUTFILE`、`WITH` 六类代表性载荷在创建 run 前就被 HTTP 400 拒绝。完整威胁模型和残余风险见 [SECURITY.md](docs/SECURITY.md)。

## 技术栈

Java 21 · Spring Boot 3.5 · Spring Data JPA · Flyway · MySQL 8.4 · Redis · Druid SQL parser · Thymeleaf + SSE · Micrometer / Actuator · springdoc · 智谱 GLM-4.6（Agent）+ GLM-4-Plus（Judge）

## 快速开始

### 前置条件

- JDK 21、Maven 3.9+
- MySQL 8.0+（在 8.4 上验证）
- Redis 5+（在 5.0 上验证）
- 可访问 `glm-4.6` 和 `glm-4-plus` 的智谱 API Key

### 1. 初始化数据库与账号

```bash
mysql -h 127.0.0.1 -P 3306 -u root -p < scripts/bootstrap.sql
```

脚本使用演示密码，请在 `.env` 中同步修改。`agent_app` 需要 `agent_probe.*` 的建表权限和 `shop.*` 的写入权限（用于首次导入演示数据）；`agent_ro` 只读；`agent_sandbox` 只能操作 `agent_sandbox_%`。

### 2. 配置

```bash
cp .env.example .env
# 修改 ZHIPU_API_KEY、MYSQL_PORT 和数据库密码
```

`.env` 已在 `.gitignore` 中，不要提交 API Key。

### 3. 启动

```bash
mvn spring-boot:run
```

打开 [http://localhost:8080](http://localhost:8080)。首次启动会自动创建 `shop` 表并写入约 127 万行演示数据（笔记本上约 10–20 秒）。设置 `agentprobe.demo.enabled=false` 可跳过导入。

### Docker（可选）

```bash
export ZHIPU_API_KEY=your-key
docker compose up --build
```

compose 会启动 MySQL 8.4（宿主端口 3307）、Redis 7（宿主端口 6380）和应用（宿主端口 8080）。首次初始化时 `scripts/bootstrap.sql` 创建 shop 库与三个数据库账号，应用负责导入演示数据。compose 使用脚本中的演示密码，若用于非本地环境请一并修改。

### 测试

```bash
mvn test
```

37 个单元测试覆盖 SQL Guard、DDL Guard、DDL 规范化、JSON 提取、评测打分和完成策略，不依赖 MySQL / Redis。

## API

| 方法 | 路径 | 用途 |
|---|---|---|
| `POST` | `/api/runs` | 创建诊断 run |
| `GET` | `/api/runs/{id}` | run、步骤与工具调用 |
| `GET` | `/api/runs/{id}/events` | SSE：`snapshot`、`status`、`step`、`notice`、`done` |
| `POST` | `/api/runs/{id}/resume` | 重新排队被中断的 run |
| `POST` | `/api/runs/{id}/cancel` | 在下一个步骤边界取消 |
| `POST` | `/api/runs/{id}/crash` | 注入崩溃，用于恢复演示 |
| `POST` | `/api/evals` | 启动 20 例评测 |
| `GET` | `/api/evals/{id}` | 实时评测进度与逐例结果 |
| `GET` | `/api/evals/{id}/compare?baseline=` | 与 baseline 比较 pass rate / cost / 延迟 |
| `POST` | `/api/evals/{id}/gate?baseline=` | 回归门禁（失败返回 `409`） |

OpenAPI 页面：`/swagger-ui.html`；健康检查：`/actuator/health`；指标：`/actuator/prometheus`。

## 设计取舍

- **显式状态机而不是自由 agent loop**：修复、取消、崩溃点和步数上限都变成可测试的状态转移。
- **REFLECT 不调用 LLM**：是否继续/修复由完成策略和步数预算决定，更便宜、可复现；LLM 负责生成和修复。
- **生产只读 + 一次性沙箱**：绝不在生产 schema 上执行 DDL；接受沙箱测量是方向性证据，而不是生产 SLA。
- **严格通过条件**：快但错误的修复不通过，没有测量的漂亮回答也不通过。
- **小而诚实的评测**：20 例足以发现 prompt 回归，但不足以证明通用 MySQL 优化能力；失败案例公开解释。

## 已知限制

- 单机 worker 池，没有分布式队列；租约和幂等契约可以迁移到队列消费者，但当前 `RunWorker` 是进程内实现。
- 沙箱复制是 O(rows)，单表上限 50 万行；大表需要快照或 clone 插件。
- 没有鉴权与多租户，UI 面向本地演示。
- LLM 适配器只针对智谱的 OpenAI 兼容接口。
- Judge 是另一个模型，存在方差；通过与否主要由确定性检查决定。

## 更多文档

- [架构](docs/ARCHITECTURE.md)：组件、数据模型、崩溃语义
- [评测](docs/EVALUATION.md)：数据集、指标、失败分析与效度威胁
- [安全](docs/SECURITY.md)：威胁模型与防护测试
- [验证记录](docs/VERIFICATION.md)：崩溃恢复、取消、SQL 防护与门禁证据
- [设计 FAQ](docs/FAQ.md)：运行时不变量、架构取舍与评测常见问题

## 许可证

本项目基于 [MIT License](LICENSE) 开源。
