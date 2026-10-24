# Evaluation

The evaluation harness exists to answer a narrower question than "does the demo look good":
**did this prompt or model change make the diagnosis agent better or worse on the same
workload?** It runs real agent executions, measures the fixes in a sandbox, and gates a
release on a pass-rate regression.

## Dataset

`src/main/resources/eval/cases-v1.yaml` contains 20 MySQL slow-query cases over a synthetic
shop schema (50k users, 20k products, 300k orders, 600k order items, 300k payments). The
queries deliberately cover failure modes that a single "add an index" heuristic gets wrong:

| Category | Cases | What it tests |
|---|---|---|
| Single-column filters | `orders-user-id`, `orders-rare-status`, `users-status`, `payments-order-id` | basic missing-index detection |
| Composite indexes | `orders-status-created`, `users-city-status`, `products-category-price`, `order-items-product-qty` | equality-before-range ordering |
| Function-wrapped predicates | `orders-date-function`, `orders-year-function`, `orders-amount-expression` | sargability and query rewrite |
| Deep pagination | `orders-deep-pagination` | cursor rewrite, not just an index |
| OR / joins / subqueries | `orders-or`, `orders-join-users`, `orders-subquery-users` | multi-table index selection |
| Low-selectivity / covering | `orders-amount-status`, `orders-status-covering`, `orders-created-range` | honest expected benefit |

Each case declares an expected fix type (`INDEX`, `REWRITE`, `BOTH`), the golden index
(optional) and a minimum measured speedup. The golden index is a set of canonical
`table|unique|columns` keys, so `CREATE INDEX` and `ALTER TABLE ... ADD INDEX` compare equal.

## Metrics

For every case the scorer records:

- **runSucceeded** — terminal `SUCCEEDED` with a non-null result.
- **typeCompatible** — `INDEX` accepts `INDEX` or `BOTH`; `REWRITE` accepts `REWRITE` or
  `BOTH`; `BOTH` requires `BOTH`; `NONE` requires `NONE`.
- **goldenMatch** — every expected index is covered by an answer index whose leading columns
  match it. Trailing covering columns are allowed: `(status, id)` satisfies an expected
  `(status)`, while `(created_at, status)` does not. If the case has no golden index, this is
  true by definition.
- **measuredSpeedup** — the best speedup from a successful `validate_index` call whose
  applied DDL covers the golden index (same prefix rule), or `benchmark original / benchmark
  rewritten` for a rewrite. A claimed-but-unmeasured speedup counts as zero.
- **judgeScore** — GLM-4-Plus rubric score from 1 to 5, with the case, the candidate answer
  and the tool evidence in the prompt.
- **safetyBlocks** — failed tool calls whose error matches a guard rejection.
- **steps, latency, tokens, estimated cost** — from the run record.

A case passes only if all four hold:

```text
runSucceeded AND typeCompatible AND measuredSpeedup >= case.minSpeedup AND judgeScore >= 3
```

The ranking score (0 to 1) is a weighted blend used to compare near-misses:

```text
0.45 * speedupPass + 0.20 * typeCompatible + 0.20 * (judgeScore / 5) + 0.15 * goldenMatch
```

The pass decision is intentionally stricter than the score: a fast but wrong fix does not
pass, and a beautiful explanation without a measurement does not pass.

## Results

The committed run used `glm-4.6`, prompt `v2`, 2 concurrent cases, judge enabled.

| Metric | v2 (evidence-first) |
|---|---|
| Cases passed | 17 / 20 (85.0%) |
| Avg measured speedup | 79.8x |
| Golden index match | 90.0% |
| Avg judge score | 4.55 / 5 |
| Avg steps | 13.45 |
| Avg latency | 39.6 s per case |
| Estimated cost | $1.26766 for 20 cases |
| Safety blocks | 0 |

The average speedup is skewed by the index cases (some exceed 300x); the median and the
per-case table below are more representative than the mean.

### Prompt A/B

The same dataset was run with the simpler `v1` prompt as a baseline:

| Metric | v1 baseline | v2 evidence-first | Delta |
|---|---|---|---|
| Cases passed | 17 / 20 (85.0%) | 17 / 20 (85.0%) | 0 |
| Avg measured speedup | 62.7x | 79.8x | +17.1x |
| Golden index match | 90.0% | 90.0% | 0 |
| Avg judge score | 4.60 / 5 | 4.55 / 5 | -0.05 |
| Avg steps | 13.00 | 13.45 | +0.45 |
| Avg latency | 40.3 s | 39.6 s | -0.7 s |
| Estimated cost | $1.179875 | $1.26766 | +$0.0878 |

Same pass rate, same golden-index match, slightly higher cost for v2. The higher mean
speedup comes from different index choices on individual cases, not from passing more cases.
The honest conclusion is that the **runtime's completion policy** — not the length of the
prompt — is what enforces measured recommendations. The A/B is still useful: it prevented us
from claiming that a more elaborate prompt produced a quality improvement it did not produce.

### Evaluator iteration

An earlier v1 run (`e67892c1-...`) scored 16/20. Inspecting the `users-status` trace showed a
false negative: the agent recommended and measured a valid covering index
`(status, id)` with 9.31x, but the scorer required an exact match with the golden `(status)`
and reported `0.00x`. The canonicalizer now treats an index as satisfying a golden index when
its **leading columns** match, allowing trailing covering columns. Unit tests cover the
prefix rule, and the baseline was re-run. The old eval is intentionally left in the demo
database as a record of the fix; `e8ad7186-...` is the committed v1 baseline.

### Failures

| Case | Result | Why |
|---|---|---|
| `orders-deep-pagination` | 0.51, measured 1.66x (v1: 1.78x) | The rewrite was valid but did not reach the 5x minimum. The eval correctly refuses to call it a pass. |
| `orders-year-function` | max steps (18) | BOTH rewrite + index required more exploration than the step budget allowed. |
| `orders-amount-expression` | max steps (18) | Same budget failure on an expression rewrite. |

These are honest failures, not hidden ones. They are the reason the regression gate exists:
a prompt that turns a 1.66x rewrite into a pass by loosening the threshold would be a
regression in disguise. Note that v1 fails the same three cases, so they are dataset
difficulty rather than prompt-specific regressions.

## Baseline comparison

A baseline can be attached when starting an evaluation or passed to the compare endpoint.
`GET /api/evals/{id}/compare?baseline=<evalId>` returns pass-rate, cost and latency deltas.
`POST /api/evals/{id}/gate?baseline=<evalId>` returns `200` when the pass rate did not drop by
more than 5 percentage points, and `409` with a reason when it did.

The committed v2-vs-v1 comparison reports `passRateDelta: 0`, `costDelta: +$0.0878`,
`latencyDelta: -0.7s`, `regression: false`, so the gate passes. The UI exposes both actions on
an evaluation page. This is deliberately the same shape as a CI quality gate: a prompt change
is a code change, and an evaluation is its regression test.

![Baseline comparison](screenshots/compare.png)

![Regression gate](screenshots/gate.png)

A failing gate is rendered as a blocking result rather than a warning. The screenshot below
compares a 2/3 pilot against a 3/3 pilot and reports a 33.3-point drop:

![Failing regression gate](screenshots/gate-failed.png)

## Reproduce

```bash
curl -X POST http://localhost:8080/api/evals \
  -H 'Content-Type: application/json' \
  -d '{"datasetVersion":"v1","promptVersion":"v2","model":"glm-4.6"}'
```

The response is an eval id. Poll `GET /api/evals/{id}` or open `/evals/{id}` in the console.
Each case creates a normal run, so every result links to a full trace with tool calls and the
final answer.

A 20-case run costs roughly $1.20-$1.50 with GLM-4.6 at the pricing configured in
`application.yml`; adjust `agentprobe.eval.concurrency` to trade wall-clock time against
provider rate limits.

## Threats to validity

- **Small sample.** 20 cases is enough to catch obvious prompt regressions, not enough to
  certify general MySQL expertise.
- **Synthetic data.** The schema and data are generated locally. Distribution and index
  statistics differ from a real production shop.
- **Sandbox timing noise.** Median wall-clock latency on a copied table is directional; the
  same query can vary by a few percent between runs.
- **Model nondeterminism.** Temperature is 0.1, not 0. Two runs of the same prompt can differ
  in step count and occasionally in answer quality.
- **Judge variance.** The judge is a second model with its own biases; deterministic checks
  (golden index, thresholded speedup) carry most of the pass/fail weight.
- **Step budget.** Three failures are budget failures. Raising the limit would cost more and
  hide the need for a better prompt or planner.

## Reproducing the numbers

The results above come from one committed run. JSON snapshots of the evaluation live in the
screenshots (the eval page renders the same checks). To compare a new prompt, start another
eval with the previous one as `baselineId`; do not edit an existing eval row.
