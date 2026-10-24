# Security model

The threat model assumes that **the LLM and its output are untrusted**. Model output can be
wrong, manipulated by the text of a slow query, or shaped by a malicious table name. It never
executes directly; every side effect passes through a typed tool and a guard.

## Trust boundaries

```text
untrusted SQL text ──> prompt (data, not instructions)
LLM output ──> JSON parser ──> tool arguments ──> SqlGuard / DdlGuard ──> DB
```

- The SQL under diagnosis is wrapped in a fenced block and explicitly labelled as untrusted
  input in the user prompt. This reduces, but does not eliminate, prompt-injection risk.
- The model cannot issue SQL directly. It can only call one of six registered tools.
- Read-only tools use a dedicated MySQL user with `SELECT, SHOW VIEW` on `shop.*` and a
  session that is explicitly set to `READ ONLY`.
- DDL is never applied to `shop`. It is applied to a disposable `agent_sandbox_*` database
  owned by a separate user whose grants cover only that prefix.

## SQL guard

`SqlGuard` combines a raw scanner and a Druid AST visitor:

| Control | Behavior |
|---|---|
| Statement type | Exactly one `SELECT` is allowed; `INSERT`, `UPDATE`, `DELETE`, `DROP`, etc. are rejected |
| Multiple statements | Stacked statements and trailing `;` separators are rejected |
| Schema qualification | `mysql.user`, `shop.orders`, and other qualified tables are rejected |
| Table allowlist | Only `users`, `products`, `orders`, `order_items`, `payments` |
| CTE | `WITH` queries are rejected; subqueries are allowed |
| Executable comments | `/*! ... */` is rejected |
| Forbidden clauses | `INTO OUTFILE`, `INTO DUMPFILE`, `FOR UPDATE`, `LOCK IN SHARE MODE`, `PROCEDURE ANALYSE` |
| Forbidden functions | `sleep`, `benchmark`, `load_file`, `get_lock`, `release_lock`, `master_pos_wait`, `sys_eval`, `sys_exec`, `uuid_short` |
| Size | 20,000 characters maximum |

Rejection happens before a run is created (`DiagnosisAgentFactory.definition`) and again
whenever the agent sends SQL to a tool, so a model cannot smuggle a payload past the first
check by rewriting it later.

## DDL guard

`DdlGuard` deliberately supports a tiny grammar instead of parsing full DDL:

- only `CREATE [UNIQUE] INDEX ... ON table (columns)` and
  `ALTER TABLE table ADD [UNIQUE] INDEX ... (columns)`;
- at most 3 index statements per validation, at most 4 columns per index;
- table must be in the allowlist, every column must exist according to the live catalog;
- no expressions, prefix lengths, `USING`, comments or multiple statements;
- index names must be unique and at most 64 characters.

The sandbox user is allowed to create and drop only databases matching `agent_sandbox_%`.
The verification database is removed in a `finally` block even when the DDL or benchmark fails.

## Resource limits

- Read queries: 5 s timeout, 100 row result cap in the production tool.
- Sandbox queries: 8 s timeout; DDL: 30 s; at most 2 sandboxes concurrently.
- Sandbox copy: at most 500,000 rows per table; only referenced tables are copied.
- Tool calls: per-tool timeout (180 s for `validate_index`) and a 120 s stale `RUNNING`
  recovery rule.
- Agent runs: 18 state transitions, 2 repairs.
- API: validation on request DTOs and structured `ProblemDetail` errors.

## Bypass tests

The following payloads were sent to `POST /api/runs` against a live instance and rejected
with HTTP 400 before any model call:

| Payload | Result |
|---|---|
| `DELETE FROM orders` | `Only SELECT statements are allowed` |
| `SELECT * FROM mysql.user` | `Schema-qualified tables are not allowed` |
| `SELECT SLEEP(5) FROM orders` | `Forbidden function: sleep` |
| `SELECT * FROM orders FOR UPDATE` | `Forbidden SQL clause detected` |
| `SELECT * FROM orders INTO OUTFILE '/tmp/x'` | `Forbidden SQL clause detected` |
| `WITH x AS (SELECT 1) SELECT * FROM x` | `CTE/WITH queries are not supported` |

Unit tests cover these cases and additional DDL edge cases (`SqlGuardTest`, `DdlGuardTest`).

![SQL guard rejection](screenshots/sql-guard.png)

## Residual risks

- **Parser differential.** Druid's MySQL parser is not identical to MySQL's grammar. The raw
  regex checks and the read-only database user are defense in depth, not a proof of
  equivalence.
- **EXPLAIN ANALYZE executes the query.** It runs inside a read-only transaction against the
  sandbox copy, but a sufficiently expensive query can still consume resources; timeouts and
  the row cap limit the blast radius.
- **Sandbox fidelity.** Data volume and statistics differ from production. Measured speedups
  are directional evidence, not a production SLA.
- **No authentication.** The demo UI and API are unauthenticated and bind to localhost by
  default. Do not expose this instance to the internet without an auth layer and TLS.
- **Secrets.** `ZHIPU_API_KEY` and database passwords live in `.env`, which is gitignored.
  `.env.example` contains placeholders only. Rotate the key before sharing a recording.
- **LLM judge bias.** The judge is another model; it can reward confident prose. The
  evaluation combines it with deterministic checks (golden index, measured speedup) so a
  judge alone cannot pass a case.

## Hardening roadmap

1. Require authentication and per-user run quotas before exposing the UI.
2. Move to a dedicated read replica with statement-level resource groups for production reads.
3. Replace the regex DDL parser with a MySQL parser plus an explicit DDL AST allowlist.
4. Add sandbox snapshots/restore to shorten verification and avoid repeated table copies.
5. Store secrets in a vault and support key rotation without restarting the app.
