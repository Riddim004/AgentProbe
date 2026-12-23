# Architecture & Design FAQ

Deep-dive Q&A covering the runtime invariants, trade-offs, and evaluation findings behind AgentProbe.

## 1. Why build a custom runtime instead of using LangChain or LangGraph?

AgentProbe's primary concerns are **durability, deterministic failure boundaries, and inspectable evaluation**, not connector breadth. The runtime needs tight transactional control over when a step is committed, what gets checkpointed alongside `agent_run`, how optimistic locking prevents split-brain recovery, and how tool calls are deduplicated on replay. Keeping the core state machine in a few hundred lines of Java makes those semantics directly testable and easy to reason about for a 6-tool domain.

## 2. How does crash recovery avoid duplicate tool side effects?

Two complementary layers:

1. **Step-level atomicity** — `CheckpointService` updates `agent_run` (`state`, `step_no`, `messages_json`, optimistic `version`) and inserts `agent_step` in the same MySQL transaction. A unique `(run_id, step_no)` key ensures recovery cannot fork a run into two histories.
2. **Idempotent tool calls** — `sha256(runId | tool | canonical args)` is stored as a unique `idempotency_key` in `tool_call`. If a worker crashes after executing a tool but before committing the step checkpoint, the recovered run re-issues the tool call and receives the persisted result rather than re-running the side effect; concurrent duplicates hit the unique index and return an "already running" conflict.

Technically this provides **at-least-once execution with idempotent replay**, not magical exactly-once delivery.

## 3. Why use a Redis lease instead of database row locks?

Database row locks tie up connections across long LLM and sandbox calls and linger until connection timeout if a worker crashes abruptly. A Redis `SET NX PX` lease expires automatically via TTL when a worker dies, and renewal/release scripts verify the owner token via Lua so a stale worker cannot evict a new owner's lease. MySQL remains the source of truth; Redis only coordinates single-worker ownership while the recovery scheduler scans for `RUNNING` runs with expired leases.

## 4. How is "evidence before opinion" enforced?

`DiagnosisCompletionPolicy` inspects the persisted `tool_call` records rather than trusting the model's prose:

- Every DDL recommended under `INDEX` or `BOTH` must be covered by a successful `validate_index` call whose measured speedup is `>= 1.2x`.
- Every `REWRITE` recommendation must have a matching successful `benchmark_query` call executing the exact rewritten SQL.

When a draft fails the policy, the runtime transitions `REFLECT → PLAN` and injects the exact policy failure reason back into the conversation so the model must measure or revise before entering `FINAL`.

## 5. How does the evaluation harness prevent reward hacking?

Pass/fail decisions are dominated by deterministic checks: the run must complete, the fix category must match, the measured speedup must clear the case threshold defined in `cases-v1.yaml`, and the recommended index must satisfy the golden-index prefix rule. The LLM judge receives the measured speedup and tool evidence explicitly and is prompted to flag discrepancies, contributing a secondary rubric score rather than overriding deterministic gates.

## 6. How representative is sandbox timing compared to production?

Sandbox benchmarks are **directional evidence, not a production SLA**. Disposable `agent_sandbox_*` databases copy only the relevant tables (capped at 500k rows per table) to answer whether MySQL's optimizer adopts the proposed index and roughly how much latency drops. Production rollout still requires replica/shadow-traffic validation; the trade-off guarantees that untrusted DDL never touches production schemas.

## 7. How are SQL injection and prompt injection mitigated?

Model outputs and user inputs are treated as untrusted at the tool boundary:

- `SqlGuard` parses statements with the Druid MySQL AST and permits only a single `SELECT` against allowlisted tables — rejecting schema-qualified tables, CTEs, executable comments, `INTO OUTFILE`, locking clauses, and side-effecting functions.
- `DdlGuard` permits only simple `CREATE INDEX` / `ALTER TABLE ... ADD INDEX` statements on verified columns with strict index and column count caps.
- Database roles enforce least privilege: `agent_ro` has `SELECT, SHOW VIEW` on `shop.*` plus `SET SESSION TRANSACTION READ ONLY`, while `agent_sandbox` is restricted to `agent_sandbox_%` databases that are dropped after verification.

Residual risks (such as parser dialect drift between Druid and MySQL, or resource cost of `EXPLAIN ANALYZE`) are documented in [SECURITY.md](SECURITY.md).

## 8. Why is the `REFLECT` phase deterministic instead of an LLM call?

Deciding whether to accept a final answer, trigger a repair nudge, or enforce step budgets is a control-plane decision governed by clear invariants. Keeping `REFLECT` deterministic makes transitions cheaper, reproducible, and unit-testable (`DiagnosisCompletionPolicyTest`), while keeping the LLM focused on hypothesis generation and repair.

## 9. Can the runtime be reused outside MySQL diagnosis?

Yes. `AgentDefinitionProvider` supplies the system prompt, tool allowlist, and step budget; tools register through `AgentTool`; and `CompletionPolicy` is a pluggable interface. Replacing the SQL toolset and completion policy adapts the same checkpointed state machine to log investigation, metrics triage, or code search.

## 10. What runtime/evaluator bugs did the benchmark catch during development?

Two concrete examples:

1. **`FINAL` step budget accounting** — Initially, the `FINAL` transition counted against the max-step budget, causing 3 cases that had already produced valid answers to fail with `Max steps exceeded`. Excluding `FINAL` from the step-budget check fixed the issue immediately.
2. **Covering-index scoring** — An earlier v1 evaluation scored 16/20 because `EvalScorer` required exact column equality and rejected a valid covering index `(status, id)` for a `(status)` golden index. Updating the scorer to accept prefix matches with trailing covering columns (covered by `EvalScorerTest`) brought the baseline to 17/20.

## 11. Why do 3 of the 20 evaluation cases still fail?

- `orders-deep-pagination` — the proposed rewrite measured `1.66x` (`1.78x` on v1), below the `5x` case threshold.
- `orders-year-function` and `orders-amount-expression` — both require a combined `BOTH` fix (query rewrite + index) and exhausted the 18-step budget before completing full verification.

Thresholds were intentionally left unchanged so the benchmark reflects real unsolved difficulty and the regression gate remains meaningful.

## 12. Why did the v2 prompt not outperform v1?

Both prompts landed on `17/20` pass rate and `90.0%` golden-index match; v2 averaged `0.45` more steps and cost ~7% more, with higher mean speedup (`79.8x` vs `62.7x`) driven by different index selections on a handful of high-selectivity cases (note that mean speedup is pulled up by 200x–300x cases compared to the median). The negative result confirms that **the runtime's completion policy and sandbox measurement — not longer prompt instructions — drive answer verifiability**.
