# Architecture

AgentProbe is a single Spring Boot process with three coupled subsystems: a durable agent
runtime, a MySQL tool layer with a disposable verification sandbox, and an evaluation harness.
There is no agent framework in the dependency tree; the control loop, checkpointing and
completion policy are implemented directly so each failure mode is observable.

## System context

```mermaid
flowchart LR
    subgraph Browser
        UI[Thymeleaf console]
        SSE[EventSource / SSE]
    end

    subgraph SpringBoot[Spring Boot 3.5 · Java 21]
        API[REST + page controllers]
        RT[AgentRuntime<br/>state machine]
        LEASE[RunLeaseService<br/>Redis lease]
        CP[CheckpointService<br/>run + step txn]
        TOOLS[ToolExecutionService<br/>idempotency + timeout]
        GUARD[SqlGuard / DdlGuard<br/>Druid AST]
        SBX[SandboxService]
        EVAL[EvalService<br/>coordinator + workers]
        JUDGE[DiagnosisJudge<br/>GLM-4-Plus]
    end

    subgraph Data
        MYSQL[(MySQL 8.4<br/>agent_probe)]
        SHOP[(MySQL shop<br/>read-only user)]
        REDIS[(Redis<br/>lease + signals)]
        SANDBOX[(Disposable DBs<br/>agent_sandbox_*)]
    end

    UI --> API
    API --> RT
    API --> EVAL
    RT --> SSE
    RT <--> LEASE
    RT --> CP --> MYSQL
    RT --> TOOLS --> GUARD
    TOOLS --> SHOP
    SBX --> SANDBOX
    SBX --> SHOP
    TOOLS --> SBX
    EVAL --> RT
    EVAL --> JUDGE
    EVAL --> MYSQL
    LEASE --> REDIS
```

## Runtime state machine

```mermaid
stateDiagram-v2
    [*] --> PLAN
    PLAN --> ACT: assistant emitted tool calls
    PLAN --> REFLECT: assistant answered
    ACT --> REFLECT: observations appended
    REFLECT --> PLAN: continue / repair
    REFLECT --> FINAL: completion policy passed
    FINAL --> [*]: SUCCEEDED
    PLAN --> FAILED: max steps / provider error
    NOTE right of REFLECT
        Deterministic policy, not another LLM call:
        - answer present -> validate JSON + completion policy
        - tools pending -> nudge only near the step budget
    end note
```

States are persisted with every step. `INIT` is accepted as an alias for `PLAN`; `DONE`,
`FAILED` and `CANCELLED` are terminal. The `FINAL` state is exempt from the max-step check so
the final answer can always be written.

## Sequence: create, execute, crash, resume

1. `POST /api/runs` validates the SQL through `SqlGuard`, materializes an `AgentDefinition`
   (system prompt, user prompt, model, tool allowlist, max steps) and inserts a `QUEUED` run.
2. `RunWorker` picks the run up. `RunLeaseService` acquires a per-run Redis lease with
   `SET NX PX`; a Lua script renews and releases only if the caller still owns the lease.
3. `AgentRuntime.execute` restores `messages_json`, `state`, `step_no` and `repair_count`, then
   loops. Each transition calls `CheckpointService.save(run, step)`, which writes the run row
   and a new `agent_step` row in one database transaction. `agent_step` has a unique
   `(run_id, step_no)` key, so a duplicate commit cannot create two step 7s.
4. Crash detection runs at the top of every loop iteration. The chaos endpoint writes a Redis
   key; the runtime drops its lease, leaves the run `RUNNING` with an expired `lease_until`,
   publishes a notice and returns. `RunRecoveryScheduler` scans every 5 seconds for
   `RUNNING` runs whose lease expired, re-queues them and publishes a recovery notice.
   A resumed worker continues from the last checkpoint instead of replaying the whole trace.
5. Tool calls are idempotent at the database level: `sha256(runId | toolName | canonical JSON
   arguments)` is unique in `tool_call`. A resumed run that re-issues the same call receives
   the stored result; a concurrent duplicate is rejected by the unique index.

## Persistence model

| Table | Purpose | Key invariant |
|---|---|---|
| `agent_run` | run header, state, message log, result, token/cost counters | one row per run, optimistic `version` |
| `agent_step` | every transition: model, reasoning, content, tool calls, observations | unique `(run_id, step_no)` |
| `tool_call` | one row per physical tool execution | unique `tool_call.idempotency_key` |
| `eval_run` | evaluation header and aggregate metrics | `baseline_id` points at another eval |
| `eval_case_result` | per-case score, checks, speedup, cost and failure reason | one row per case per eval |

Flyway owns the schema; Hibernate runs with `ddl-auto: validate`.

## Tool layer and sandbox

The diagnosis agent has six tools: `list_tables`, `describe_table`, `explain_query`,
`sample_rows`, `benchmark_query`, and `validate_index`.

- Production reads use a separate read-only JDBC pool (`agent_ro`). `ShopJdbc` sets
  `SET SESSION TRANSACTION READ ONLY` and applies query timeouts and row limits.
- `SqlGuard` parses input with the Druid MySQL AST. It accepts exactly one `SELECT`, rejects
  schema-qualified tables, CTEs, executable comments, `INTO OUTFILE`, locking clauses and a
  denylist of side-effecting functions, then enforces the table allowlist.
- `validate_index` never touches the production schema. `SandboxService` creates a database
  named `agent_sandbox_<run>_<step>_<suffix>`, copies only the referenced tables
  (`CREATE TABLE ... LIKE` + `INSERT ... SELECT`, capped at 500k rows per table), applies the
  DDL there, and measures median wall-clock latency before and after. It records `EXPLAIN`
  JSON for both plans and always drops the database in a `finally` block. A semaphore limits
  concurrent sandboxes.
- `DdlGuard` accepts only simple `CREATE INDEX` / `ALTER TABLE ... ADD INDEX` statements,
  caps the number of indexes and columns, checks table/column existence and rejects
  multi-statement payloads.

## Evidence-first completion

`DiagnosisCompletionPolicy` is executed before a run may enter `FINAL`. For `INDEX` or `BOTH`
recommendations, the recommended DDL must be a canonical subset of a successful
`validate_index` call and the measured speedup must be at least 1.2x. For `REWRITE` or `BOTH`,
the exact rewritten SQL must have been executed by `benchmark_query`. The policy returns a
concrete reason, which the runtime feeds back to the model as a repair nudge. This is the
difference between "the model said it would be faster" and "the model measured it".

## Evaluation harness

`EvalService` loads `eval/cases-v1.yaml`, submits cases to a bounded worker pool (default 2),
and creates a normal agent run for each case through `RunService`. It waits for terminal
status, scores the result with `EvalScorer`, asks `DiagnosisJudge` (GLM-4-Plus) for a
rubric-based 1-5 score, and persists a case result. Aggregate metrics include pass rate,
average measured speedup, judge score, steps, latency, tokens, estimated cost, golden-index
match rate and safety blocks.

A baseline evaluation can be attached by id. `GET /api/evals/{id}/compare` reports deltas;
`POST /api/evals/{id}/gate` fails when the pass rate drops by more than the configured
threshold (5 percentage points by default). The gate is designed to run after a prompt or
model change, before merging it.

## Extension points

- Add a new agent by implementing `AgentDefinitionProvider` and registering its tools. The
  runtime is agent-agnostic.
- Add a new completion rule by implementing `AgentCompletionPolicy`; the diagnosis policy is
  one bean today.
- Add an evaluation dataset by placing another YAML file under `src/main/resources/eval` and
  extending `EvalDatasetLoader`.
- Swap the model by changing `agentprobe.llm.model`; the adapter speaks the OpenAI-compatible
  chat-completions protocol.

## Deliberate non-goals

- No multi-agent orchestration. A single explicit state machine is easier to checkpoint,
  debug and evaluate than a hierarchy of autonomous agents for this task.
- No vector database or RAG layer. The schema is discovered live through tools; stale
  embeddings would be a liability for slow-query diagnosis.
- No distributed queue. MySQL + a Redis lease is enough for a demo and keeps the failure
  semantics inspectable. A production version would replace `RunWorker` with a durable queue
  and keep the same lease/idempotency contracts.
