# Verification log

This file records the end-to-end checks behind the numbers in the README. The demo database
was left running; run ids are real and can be opened in the console.

## Unit and build checks

```text
$ mvn test
Tests run: 37, Failures: 0, Errors: 0, Skipped: 0

$ mvn -DskipTests package
BUILD SUCCESS
```

Coverage is focused on the security and scoring boundaries: `SqlGuard`, `DdlGuard`,
`DdlNormalizer` prefix matching, JSON extraction, `EvalScorer`, and
`DiagnosisCompletionPolicy`.

## Diagnosis run

A v2 run on `SELECT * FROM orders WHERE DATE(created_at) = '2026-05-01'`:

- 12 state transitions, 50.3 s, 11,697 tokens, estimated cost `$0.07512`.
- `validate_index` measured 62.55x on `orders(created_at)` in the sandbox (69.4 ms → 1.1 ms
  in the tool output; the agent also benchmarked the rewrite).
- The final JSON passed the completion policy and included the measured evidence.
- Run id: `67c68681-376e-4d5f-b5f4-1b9734622638`; it can be opened in the console.

## Crash / resume

Run `ab953f08-6daa-4d0f-a3de-1226020c94d7`:

1. Created from the dashboard with the `orders-date` sample.
2. At step 3, `Simulate crash` was clicked. The runtime dropped its lease at the next loop
   boundary and returned; the page received the notice
   `Crash scheduled for the next step boundary...`.
3. About five seconds later the recovery scheduler logged
   `recovering stale run ... from step 4` and published
   `Recovered a stale run at step 4. Resuming from the last checkpoint.`
4. The run resumed at step 4, completed at step 15, and returned a final answer.
5. The rendered trace contained step numbers `1..15` with **no duplicates**. No second
   `validate_index` record was created for the same arguments (idempotency key).
6. Screenshot: `docs/screenshots/run-final.png`.

This exercises the stale-lease scan, the checkpoint restore, and the tool idempotency path.
It does not prove exactly-once semantics for arbitrary external side effects; see
`docs/ARCHITECTURE.md` for the failure window.

## Cancellation

Run `483da5a6-a06b-422f-b30f-9f822fec01b8` was created with the same agent, then
`POST /api/runs/{id}/cancel` was called while it was running. The worker stopped at step 2
with status `CANCELLED` and error `Cancelled by user`.

## SQL guard

All of these returned HTTP 400 before a run was created:

```text
DELETE FROM orders                     -> Only SELECT statements are allowed
SELECT * FROM mysql.user              -> Schema-qualified tables are not allowed
SELECT SLEEP(5) FROM orders           -> Forbidden function: sleep
SELECT * FROM orders FOR UPDATE       -> Forbidden SQL clause detected
SELECT * FROM orders INTO OUTFILE ... -> Forbidden SQL clause detected
WITH x AS (...) SELECT * FROM x       -> CTE/WITH queries are not supported
```

The UI error state is captured in `docs/screenshots/sql-guard.png`.

## Evaluation

| Run | Prompt | Result | Avg measured speedup | Avg judge | Cost |
|---|---|---|---|---|---|
| `12a053a8-...` | v2 | 17/20 (85%) | 79.8x | 4.55 | $1.26766 |
| `e8ad7186-...` | v1 | 17/20 (85%) | 62.7x | 4.60 | $1.179875 |

An earlier v1 run `e67892c1-...` scored 16/20 before the scorer was changed to accept a
valid covering index `(status, id)` for the `(status)` golden index. The old eval is retained
for auditability; `e8ad7186-...` is the committed baseline.

The v2-vs-v1 comparison returned `passRateDelta: 0`, `regression: false`, and the gate
returned HTTP 200. A deliberately failing gate (2/3 vs 3/3) returned HTTP 409 and rendered
`GATE FAILED` with a 33.3-point drop; see `docs/screenshots/gate-failed.png`.

## Sandbox cleanup

After all runs and evaluations:

```sql
SHOW DATABASES LIKE 'agent_sandbox_%';
-- empty
```

`SandboxService` drops each disposable database in a `finally` block; the verification query
confirmed no leftovers.

## What is not covered automatically

- The crash/resume and cancellation paths were exercised through the running app, not in CI.
  A deterministic integration test would need MySQL and Redis services and a fake LLM; that
  is the next test-infrastructure investment.
- The LLM calls are nondeterministic. The recorded numbers are from one run at temperature
  0.1; re-running the eval can change individual cases.
- The Docker files were added but not executed on a machine without Docker. The local
  portable MySQL/Redis setup is the verified path.
