# 面试材料

> 这份文档是项目的"讲解稿"，不是 README 的替代品。数字来自仓库里真实的 20 例评测与崩溃恢复实验；如果面试官追问，直接打开控制台和数据库记录。

## 一句话介绍

AgentProbe 是一个用 Java 实现的可恢复 Agent 运行时：它诊断 MySQL 慢查询，把候选索引放进一次性沙箱数据库实测，只有拿到测量结果才允许给出推荐；同时用 20 例评测集和回归门禁约束 prompt 迭代。

## 简历写法

- 独立设计并实现 Java Agent 运行时（Spring Boot 3 / Java 21）：显式状态机驱动 PLAN→ACT→REFLECT→FINAL，逐步 checkpoint 到 MySQL，Redis 租约防并发，幂等键保证工具调用可重放；注入崩溃后自动从断点恢复，0 重复副作用、无重复步骤。
- 实现证据优先的 MySQL 诊断 Agent：先只读探查 schema，再在一次性沙箱库中复制表、应用 DDL、用 EXPLAIN ANALYZE 测中位延迟；完成策略强制"未测量不得推荐"，Druid AST + DDL 白名单拦截 6 类危险输入。
- 搭建 20 例慢查询评测与回归门禁：pass rate 17/20，平均实测加速 79.8x，golden index 命中率 90%，LLM judge 4.55/5；支持 baseline 对比与 5% 阈值 gate，用于 prompt / model 变更的回归检测。

如果简历只能写两行，保留第 1 行和第 3 行；第 2 行留到面试展开。

## 30 秒讲述

> 我做的是一个 MySQL 慢查询诊断 Agent。和常见的"让大模型直接给建议"不同，它不会直接说"加个索引就好了"。它先通过只读账号看表结构和执行计划，然后在一次性的沙箱数据库里复制相关表，真的把索引建出来，用 EXPLAIN ANALYZE 测前后延迟。运行时是显式状态机，每一步都写进 MySQL；进程被杀掉后，恢复调度器会从断点继续，工具调用有幂等键，不会重复产生副作用。最后我做了 20 个慢查询的评测集，把"是否测到加速"和"索引是否命中"作为硬性通过条件，再配一个和 baseline 比较的回归门禁。当前结果是 17/20、平均实测加速 79.8 倍，失败的 3 个也都在页面上如实展示。

## 项目结构怎么讲

1. **运行时**：`RunService` 创建 run，`RunWorker` 消费，`AgentRuntime` 执行状态机。
2. **一致性**：`CheckpointService` 把 run 与 step 放在同一事务；`agent_step(run_id, step_no)` 唯一；`tool_call.idempotency_key` 唯一；`RunLeaseService` 用 Redis `SET NX PX` + Lua 续约/释放。
3. **工具与安全**：`SqlGuard` 基于 Druid AST 只允许单条 SELECT；`DdlGuard` 只接受简单 CREATE INDEX；`SandboxService` 用独立的 `agent_sandbox_%` 用户创建/销毁沙箱。
4. **完成策略**：`DiagnosisCompletionPolicy` 在进入 FINAL 前校验推荐 DDL 是否被同名 validate_index 证据覆盖，speedup 是否 >= 1.2；不满足就转 REPAIR。
5. **评测**：`EvalService` 为每个 case 创建真实 run，`EvalScorer` 做确定性打分，`DiagnosisJudge` 做 1-5 分评审，gate 比较 baseline。

## 高频追问

### 1. 为什么不用 LangChain / LangGraph？

这个项目的核心卖点是可恢复性和可评测性，不是工具生态。我需要精确控制每一步写什么、什么时候 checkpoint、崩溃后从哪里恢复；通用框架会把这些语义藏在抽象后面。运行时本身只有几百行，直接实现更容易解释和测试。框架适合快速接很多工具，但我这里只有 6 个工具，收益不大。如果未来要接多 Agent 或人类审批，我会重新评估。

### 2. 崩溃恢复怎么保证不重复执行工具？

分两层。第一层是步骤级一致性：run 的状态、step_no、messages 和 step 行在同一个事务里提交，恢复时只会从已经提交的状态继续；`(run_id, step_no)` 唯一，重复提交会失败而不是产生两条记录。第二层是工具幂等：`sha256(runId|tool|规范化参数)` 作为 `tool_call` 的唯一键，恢复后重新发起同样的调用会直接返回已存结果，并发重复会被唯一索引挡住并返回"already running"。

严格说这不是 exactly-once：工具已执行但 checkpoint 尚未提交时崩溃，恢复后工具会被再次请求，只是幂等键让它不会产生第二次真实副作用。这是 at-least-once + 幂等的组合，也是外部副作用场景更现实的语义。

### 3. 为什么用 Redis 租约？数据库行锁不行吗？

行锁在进程崩溃后要等连接超时或人工清理，而且长事务会长期占用连接。Redis 的 `SET NX PX` 带 TTL，进程没了租约自动过期；续约和释放用 Lua 校验 owner，避免旧 worker 误删新 worker 的租约。数据库仍然是事实来源，租约只负责"同一时刻只有一个执行者"。租约过期后恢复调度器扫描 RUNNING 且 lease_until 已过期的 run。

### 4. "证据优先"具体卡在哪？

`DiagnosisCompletionPolicy` 不是看模型说了什么，而是回查 `tool_call` 表：推荐里的每个 DDL 必须被某个成功的 `validate_index` 调用完整覆盖，且该调用测量到的 speedup >= 1.2；如果是 REWRITE，则必须有一次成功的 `benchmark_query` 执行过完全相同的改写 SQL。不满足就返回具体原因，运行时把原因作为 nudge 塞回对话，让模型继续修。这样模型不能靠"expected_effect: 10x"蒙混过关。

### 5. 评测怎么防止模型"刷分"？

通过条件由确定性检查主导：run 必须成功、修复类型必须匹配、实测加速必须达到 case 阈值、索引必须与 golden index 一致，judge 只占一部分权重。judge 的 prompt 里也会给出实测 speedup 和工具证据，并要求它指出证据不一致。阈值写在 YAML 里，不由模型输出决定。失败原因会持久化并在页面上展示。

### 6. 沙箱测量和生产环境能一样吗？

不能，我在文档里也写明了。沙箱只复制相关表、限制 50 万行、使用临时库，测的是方向性收益，不是生产 SLA。它解决的是"这个索引到底有没有被执行计划采用、大概能快多少"的问题；真实上线前仍然需要从库/影子库验证。这个取舍是为了安全：绝不在生产 schema 上执行 DDL。

### 7. SQL 注入和提示注入怎么防？

SQL 输入在进入模型前就过 `SqlGuard`，模型后续生成的每条 SQL 也会再过一遍；只读账号 + `SET SESSION TRANSACTION READ ONLY` 是最后一道防线。DDL 只允许两种简单语法，列必须真实存在，索引数量/列数有上限。沙箱用户只能操作 `agent_sandbox_%`，用完即删。SQL 文本在 prompt 中明确标记为"untrusted input"，但我不把它当作安全边界——真正的边界是工具层的校验。残余风险包括 Druid 与 MySQL 语法差异、EXPLAIN ANALYZE 的资源消耗。

### 8. 为什么 REFLECT 不调用 LLM？

这里要做的是"是否继续/是否修复"的控制决策，规则足够：没有工具调用就看能否解析 JSON 并通过完成策略；有工具调用就检查是否接近步数上限、是否还没有测量。用确定性策略更便宜、可复现、可测试；LLM 负责生成方案和修复，控制器负责验收。把两者分开后，评测结果也更容易归因。

### 9. 这个运行时能复用到别的场景吗？

可以。`AgentDefinitionProvider` 负责提供 system prompt、工具白名单和最大步数，工具通过 `AgentTool` 注册；完成策略是一个接口。把 MySQL 工具换成日志查询、指标查询或代码检索，运行时和 checkpoint 机制不用动。当前只实现了一个业务 Agent，是为了把一条链路做深，而不是堆场景。

### 10. 最难的地方是什么？

两个：第一是崩溃恢复的边界，尤其是"工具已执行、步骤未提交"的窗口，最后用幂等键解决；第二是完成策略和模型自由度的平衡。早期 `FINAL` 步骤被算进最大步数，评测里有 3 个 case 明明已经得出答案却报 `Max steps exceeded`，定位后把 FINAL 排除在步数检查外并重跑，才得到现在的结果。这个过程也说明评测不是摆设：它抓到了运行时 bug。

### 11. 为什么还有 3 个 case 失败？

一个是深分页改写只测到 1.66x，低于 5x 阈值；另外两个是 BOTH（改写 + 索引）在 18 步预算内没走完。我没有通过降低阈值来"修复"它们，因为那会让评测失去意义。下一步是更好的规划（先判断是否需要 BOTH、优先验证收益最高的方案）和自适应步数预算，而不是放宽标准。

### 12. 79.8x 这个数字可信吗？

它是 20 个 case 的平均实测加速，被几个高选择性索引 case（200x-300x）拉高了；单看中位数会低一些。每个数字都来自沙箱里的 EXPLAIN ANALYZE 前后中位延迟，页面可以逐条点进 run 看工具证据。它不是生产性能承诺，面试时我会主动说明这一点。

### 13. 你的 v2 prompt 比 v1 更好吗？

数据没有支持这个结论。两个 prompt 都是 17/20，golden index 命中率都是 90%；v2 平均多 0.45 步、成本高约 7%，平均加速的差异主要来自个别 case 的索引选择，而不是多通过了 case。我的结论是：在这个场景里，真正保证"答案有证据"的是运行时的 completion policy 和沙箱校验，而不是 prompt 写得多复杂。这个负结果让我避免把"写了更长的 prompt"包装成成果，也说明评测集确实能阻止自欺。

早期还有一次 v1 只拿到 16/20，是我自己的打分器把合法的覆盖索引 `(status, id)` 判成不匹配。我把匹配规则改成"候选索引的前缀覆盖 golden index"并补了单测，然后重跑了 baseline。这段经历可以说明评测器本身也需要被测试。

## 可以承认的不足

- 单机调度，没有真正的分布式队列；租约和幂等契约可以平移到队列消费者，但目前 `RunWorker` 是进程内线程池。
- 评测集只有 20 条，覆盖的是典型慢查询模式，不是 MySQL 优化器的完整测试集。
- 没有鉴权，控制器默认面向本地演示。
- 沙箱复制是 O(rows) 的，大表需要快照/克隆方案。
- 只适配了智谱的 OpenAI 兼容接口，没有做多 provider 路由。

## 演示顺序（3 分钟）

1. 打开首页，指出 Runtime loop、当前统计和最近 run。
2. 选一个示例 SQL 启动诊断，展示 SSE 实时 trace：PLAN / ACT / REFLECT 的状态与工具证据。
3. 点击 Simulate crash，指出 notice 和恢复后的 "Recovered a stale run at step N"；说明步骤号连续、无重复。
4. 打开一个成功 run，展开 Tool calls，指出 `validate_index` 的 speedup 与最终 JSON 一致。
5. 打开 Evaluations，展示 17/20、79.8x、4.55 judge；打开一个失败 case 说明为什么失败。
6. 最后用 Compare / Gate 说明 prompt 变更如何做回归门禁。

## 不要夸大

- 不要说"exactly-once"；说 at-least-once + 幂等。
- 不要说"生产可用"；说本地可运行的 MVP，列清楚限制。
- 不要把沙箱加速说成生产提升；说方向性实测。
- 不要说"完全防住提示注入"；说工具层有强制校验，仍有残余风险。
