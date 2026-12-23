# AgentProbe

[![CI](https://github.com/Riddim004/AgentProbe/actions/workflows/ci.yml/badge.svg)](https://github.com/Riddim004/AgentProbe/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**A durable Java agent runtime that diagnoses MySQL slow queries — and refuses to recommend a fix it has not measured.**

AgentProbe runs an explicit `PLAN → ACT → REFLECT → FINAL` loop over read-only schema tools. Candidate indexes are built in a disposable MySQL sandbox and timed before and after the change; `EXPLAIN`/`EXPLAIN ANALYZE` capture the plan. A completion policy blocks the final answer until the recommended fix has matching measured evidence. Every state transition is checkpointed, so a killed process resumes from the last committed step.

[中文 README](README.zh-CN.md) · [Architecture](docs/ARCHITECTURE.md) · [Evaluation](docs/EVALUATION.md) · [Security](docs/SECURITY.md) · [FAQ](docs/FAQ.md)

![AgentProbe dashboard](docs/screenshots/dashboard.png)

## Why another agent project?

A chatbot can say "add an index on `user_id`". It cannot tell you whether MySQL actually chose that index, how much faster the query became, or what happens if the process dies halfway through a 15-step investigation. AgentProbe treats those as first-class engineering problems:

- **Durable execution** — run state, messages and every step live in MySQL. A Redis lease prevents two workers from executing the same run; the recovery scheduler resumes stale runs after a crash.
- **Replay-safe tools** — `sha256(runId | tool | canonical args)` is unique in `tool_call`, so a resumed run receives the stored result instead of repeating side effects.
- **Evidence before opinion** — `INDEX`/`BOTH` recommendations must match a successful `validate_index` call with a measured speedup; `REWRITE` recommendations must have been benchmarked.
- **Disposable verification** — production is read-only; DDL and before/after timing happen in `agent_sandbox_*` databases that are always dropped.
- **Regression gate** — a 20-case evaluation harness creates real runs, scores them with deterministic checks plus an LLM judge, and compares a new prompt/model against a stored baseline.

No LangChain, LangGraph or vector database. The runtime is a few hundred lines of Java built to make failure semantics inspectable.

## Runtime and recovery

![Crash recovery trace](docs/screenshots/run-final.png)

The screenshot above shows a real run that was deliberately crashed at step 4, recovered by the scheduler and completed at step 15 — with **no duplicate step numbers and no duplicate tool effects**. The notice banner records the recovery point; the trace continues from the checkpoint.

```mermaid
stateDiagram-v2
    [*] --> PLAN
    PLAN --> ACT: tool calls
    PLAN --> REFLECT: answer
    ACT --> REFLECT: observations
    REFLECT --> PLAN: repair / continue
    REFLECT --> FINAL: completion policy passed
    FINAL --> [*]
```

A step is committed together with the run row:

```text
BEGIN
  INSERT agent_step(run_id, step_no, state, messages, tool_calls, observations)
  UPDATE agent_run SET state = ?, step_no = ?, messages_json = ?, ... WHERE id = ? AND version = ?
COMMIT
```

`agent_step` has a unique `(run_id, step_no)` key and `agent_run` uses optimistic locking, so a recovery cannot fork a run into two histories.

## Architecture

![AgentProbe architecture](docs/architecture.png)

The runtime, checkpoint store, sandbox and evaluation harness are separate components with explicit boundaries. See [ARCHITECTURE.md](docs/ARCHITECTURE.md) for the full data model and failure semantics.

## Evaluation

The harness runs 20 slow-query cases over a synthetic 1.27M-row shop schema. Each case checks the fix type, the golden index (when applicable), the measured speedup and a 1–5 rubric score from GLM-4-Plus. The pass decision is deliberately strict: no measurement, no pass.

| Metric | v1 baseline prompt | v2 evidence-first prompt |
|---|---|---|
| Cases passed | **17 / 20 (85.0%)** | **17 / 20 (85.0%)** |
| Avg measured speedup | 62.7x | **79.8x** |
| Golden index match | **90.0%** | **90.0%** |
| Avg judge score | **4.60 / 5** | 4.55 / 5 |
| Avg steps | **13.00** | 13.45 |
| Estimated cost (20 cases) | **$1.179875** | $1.26766 |

The two prompts land on the same pass rate and golden-index match. v2 costs about 7% more and averages 0.45 more steps; its higher mean speedup comes from different index choices on a few cases, not from passing more cases. That is a useful negative result: **the runtime's evidence policy, not prompt length, is what makes an answer verified.**

An earlier v1 run scored 16/20 because the scorer required an exact golden-index match and
rejected a valid covering index `(status, id)`. The scorer now accepts trailing covering
columns (with tests); the committed baseline was re-run. The earlier eval remains in the
demo database and is explained in [EVALUATION.md](docs/EVALUATION.md).

The three v2 failures are shown in the UI rather than filtered out:

- `orders-deep-pagination` — the rewrite was measured at only 1.66x, below the 5x case threshold.
- `orders-year-function` / `orders-amount-expression` — the agent hit the 18-step budget before finishing a `BOTH` fix.

These are useful failures: they show the difference between a plausible answer and a verified one, and they are exactly what the regression gate protects against. v1 fails the same three cases (with 1.78x on the rewrite), so the prompt version does not change which cases are genuinely hard.

![Evaluation detail](docs/screenshots/eval.png)

`GET /api/evals/{id}/compare` reports pass-rate, cost and latency deltas against a baseline. `POST /api/evals/{id}/gate` returns `200` when the pass rate did not drop by more than 5 percentage points, and `409` with a reason when it did. The same actions are available on the evaluation page.

## Trust boundaries

Model output is untrusted. Every SQL and DDL statement passes a guard before it reaches a connection:

- `SqlGuard` uses the Druid MySQL AST: exactly one `SELECT`, allowlisted tables, no schema-qualified tables, CTEs, executable comments, `INTO OUTFILE`, locking clauses or side-effecting functions.
- `DdlGuard` accepts only simple `CREATE INDEX` / `ALTER TABLE ... ADD INDEX` statements, with column-existence checks and hard caps on index and column count.
- `agent_ro` has `SELECT, SHOW VIEW` on `shop.*`; the sandbox user can only manage databases matching `agent_sandbox_%`.

Six representative payloads (`DELETE`, `mysql.user`, `SLEEP`, `FOR UPDATE`, `INTO OUTFILE`, `WITH`) were rejected with HTTP 400 before any model call. See [SECURITY.md](docs/SECURITY.md) for the full threat model and residual risks.

## Stack

Java 21 · Spring Boot 3.5 · Spring Data JPA · Flyway · MySQL 8.4 · Redis · Druid SQL parser · Thymeleaf + SSE · Micrometer/Actuator · springdoc · Zhipu GLM-4.6 (agent) + GLM-4-Plus (judge)

## Quick start

### Prerequisites

- JDK 21 and Maven 3.9+
- MySQL 8.0+ (tested on 8.4)
- Redis 5+ (tested on 5.0)
- A Zhipu API key with access to `glm-4.6` and `glm-4-plus`

### 1. Create databases and users

```bash
mysql -h 127.0.0.1 -P 3306 -u root -p < scripts/bootstrap.sql
```

The script uses demo passwords. Change them and keep `.env` in sync. The `agent_app` user needs `ALL` on `agent_probe.*` (Flyway migrations) and `shop.*` (demo seeding); `agent_ro` is the read-only production path; `agent_sandbox` owns only `agent_sandbox_%` disposable databases.

### 2. Configure

```bash
cp .env.example .env
# edit .env: ZHIPU_API_KEY, MYSQL_PORT, passwords
```

`application.yml` imports `.env` as properties. `.env` is gitignored; never commit the API key.

### 3. Run

```bash
mvn spring-boot:run
```

Open [http://localhost:8080](http://localhost:8080). On the first boot the demo seeder creates the `shop` schema and inserts 1.27M rows (about 10–20 seconds on a laptop). Set `agentprobe.demo.enabled=false` to skip seeding.

The app runs Flyway on `agent_probe`, validates the JPA schema, and starts the recovery scheduler. No Redis/MySQL Docker setup is required if both are installed locally.

### Docker (optional)

```bash
export ZHIPU_API_KEY=your-key
docker compose up --build
```

The compose file starts MySQL 8.4 (host port 3307), Redis 7 (host port 6380) and the app
(host port 8080). `scripts/bootstrap.sql` creates the shop database and the three database
roles on first initialization; demo data is seeded by the application. The compose environment
uses the demo passwords from the script, so change both together for anything beyond a local
demo.

### Tests

```bash
mvn test
```

37 unit tests cover the SQL guard, DDL guard, DDL canonicalization, JSON extraction, evaluation scoring and completion policy. They do not require MySQL or Redis.

## API

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/runs` | create a diagnosis run |
| `GET` | `/api/runs` | recent runs |
| `GET` | `/api/runs/{id}` | run, steps and tool calls |
| `GET` | `/api/runs/{id}/events` | SSE: `snapshot`, `status`, `step`, `notice`, `done` |
| `POST` | `/api/runs/{id}/resume` | re-queue an interrupted run |
| `POST` | `/api/runs/{id}/cancel` | cancel at the next step boundary |
| `POST` | `/api/runs/{id}/crash` | inject a crash for the recovery demo |
| `POST` | `/api/evals` | start a 20-case evaluation |
| `GET` | `/api/evals/{id}` | live evaluation and per-case results |
| `GET` | `/api/evals/{id}/compare?baseline=` | pass-rate, cost and latency deltas |
| `POST` | `/api/evals/{id}/gate?baseline=` | regression gate (`409` on failure) |

OpenAPI UI: `/swagger-ui.html`. Health: `/actuator/health`. Metrics: `/actuator/prometheus`.

## Project layout

```text
src/main/java/com/agentprobe/
  agent/       runtime, state machine, checkpoints, leases, SSE
  tools/sql/   SQL guard, DDL guard, sandbox, read-only executor
  diagnosis/   prompt definition, completion policy
  eval/        dataset, scorer, judge, coordinator, gate
  web/         REST controllers, pages, DTOs
  demo/        deterministic 1.27M-row shop seeder
src/main/resources/
  prompts/     diagnosis-v1.md / diagnosis-v2.md
  eval/        cases-v1.yaml (20 cases)
  templates/   dashboard, run trace, evaluations
```

## Design trade-offs

- **Explicit state machine instead of a free-form agent loop.** Repairs, cancellation, crash points and max-step enforcement become testable transitions instead of implicit prompt behavior.
- **Deterministic REFLECT.** Deciding whether to continue or repair does not need another LLM call; it needs the completion policy and the step budget.
- **Read-only production, disposable sandbox.** Never risk DDL on the real schema; accept that sandbox timing is directional evidence, not a production SLA.
- **Strict pass criteria.** A fast-but-wrong fix fails, and an eloquent answer without evidence fails. The gate exists to prevent loosening thresholds to make numbers look better.
- **Small, honest evaluation.** 20 cases are enough to catch prompt regressions, not enough to certify MySQL expertise. Failures are reported and explained.

## Known limitations

- Single-node worker pool; the lease/idempotency contracts are designed to be portable to a durable queue, but no distributed queue is implemented.
- Sandbox table copies are O(rows), capped at 500k rows per table; large tables need snapshots or clone plugins.
- No authentication or multi-tenancy; the UI is a local demo.
- The LLM adapter targets the OpenAI-compatible Zhipu endpoint; no provider routing.
- The judge is another model with its own variance; deterministic checks carry most of the pass/fail weight.

## More

- [Architecture](docs/ARCHITECTURE.md) — components, data model, crash semantics
- [Evaluation](docs/EVALUATION.md) — dataset, metrics, failures, threats to validity
- [Security](docs/SECURITY.md) — threat model and guard tests
- [Verification log](docs/VERIFICATION.md) — crash/resume, cancellation, guard and gate evidence
- [Design FAQ](docs/FAQ.md) — runtime invariants, trade-offs, and evaluation Q&A

## License

MIT — see [LICENSE](LICENSE).
