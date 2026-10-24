package com.agentprobe.eval;

import com.agentprobe.web.dto.RunView;
import com.agentprobe.web.dto.ToolCallView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class EvalScorerTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private DiagnosisJudge judge;
    private EvalScorer scorer;

    @BeforeEach
    void setUp() {
        judge = mock(DiagnosisJudge.class);
        lenient().when(judge.judge(any(), any(), anyString(), anyDouble()))
                .thenReturn(new JudgeResult(5, "pass", "correct and measured"));
        scorer = new EvalScorer(judge, mapper);
    }

    @Test
    void passesWhenIndexMatchesGoldenAndSpeedupIsMeasured() throws Exception {
        EvalCase evalCase = new EvalCase("c1", "orders by user", "SELECT * FROM orders WHERE user_id = 1",
                100, "INDEX", List.of(new EvalCase.ExpectedIndex("orders", List.of("user_id"))), 5.0, 1.0, null);

        Evaluation evaluation = scorer.evaluate(evalCase, run("SUCCEEDED",
                answer("INDEX", "CREATE INDEX idx_orders_user ON orders(user_id)"),
                validateToolCall("CREATE INDEX idx_orders_user ON orders(user_id)", 20.0)));

        assertThat(evaluation.passed()).isTrue();
        assertThat(evaluation.typeCompatible()).isTrue();
        assertThat(evaluation.goldenMatch()).isTrue();
        assertThat(evaluation.speedupPass()).isTrue();
        assertThat(evaluation.score()).isEqualTo(1.0);
    }

    @Test
    void failsWhenMeasuredSpeedupIsBelowCaseThreshold() throws Exception {
        EvalCase evalCase = new EvalCase("c2", "deep pagination", "SELECT * FROM orders LIMIT 20 OFFSET 200000",
                200, "REWRITE", List.of(), 5.0, 1.0, null);

        Evaluation evaluation = scorer.evaluate(evalCase, run("SUCCEEDED",
                rewriteAnswer("SELECT id FROM orders LIMIT 20"),
                benchmarkToolCall("SELECT * FROM orders LIMIT 20 OFFSET 200000", 80.0),
                benchmarkToolCall("SELECT id FROM orders LIMIT 20", 40.0)));

        assertThat(evaluation.passed()).isFalse();
        assertThat(evaluation.speedupPass()).isFalse();
        assertThat(evaluation.measuredSpeedup()).isEqualTo(2.0);
        assertThat(evaluation.failureReason()).contains("below");
        assertThat(evaluation.score()).isEqualTo(0.55);
    }

    @Test
    void failsWhenRecommendedIndexDoesNotMatchGoldenIndex() throws Exception {
        EvalCase evalCase = new EvalCase("c3", "orders by user", "SELECT * FROM orders WHERE user_id = 1",
                100, "INDEX", List.of(new EvalCase.ExpectedIndex("orders", List.of("user_id"))), 2.0, 1.0, null);

        Evaluation evaluation = scorer.evaluate(evalCase, run("SUCCEEDED",
                answer("INDEX", "CREATE INDEX idx_orders_status ON orders(status)"),
                validateToolCall("CREATE INDEX idx_orders_status ON orders(status)", 30.0)));

        assertThat(evaluation.goldenMatch()).isFalse();
        assertThat(evaluation.measuredSpeedup()).isZero();
        assertThat(evaluation.passed()).isFalse();
    }

    @Test
    void failsWhenTypeIsIncompatible() throws Exception {
        EvalCase evalCase = new EvalCase("c4", "orders by user", "SELECT * FROM orders WHERE user_id = 1",
                100, "INDEX", List.of(), 2.0, 1.0, null);

        Evaluation evaluation = scorer.evaluate(evalCase, run("SUCCEEDED",
                rewriteAnswer("SELECT * FROM orders WHERE user_id = 1 AND 1 = 1"),
                benchmarkToolCall("SELECT * FROM orders WHERE user_id = 1", 50.0),
                benchmarkToolCall("SELECT * FROM orders WHERE user_id = 1 AND 1 = 1", 10.0)));

        assertThat(evaluation.typeCompatible()).isFalse();
        assertThat(evaluation.passed()).isFalse();
    }

    @Test
    void acceptsCoveringIndexWhenGoldenIsAPrefix() throws Exception {
        EvalCase evalCase = new EvalCase("c6", "users by status", "SELECT id FROM users WHERE status = 0",
                90, "INDEX", List.of(new EvalCase.ExpectedIndex("users", List.of("status"))), 2.0, 1.0, null);

        Evaluation evaluation = scorer.evaluate(evalCase, run("SUCCEEDED",
                answer("INDEX", "CREATE INDEX idx_users_status_id ON users(status, id)"),
                validateToolCall("CREATE INDEX idx_users_status_id ON users(status, id)", 9.31)));

        assertThat(evaluation.goldenMatch()).isTrue();
        assertThat(evaluation.measuredSpeedup()).isEqualTo(9.31);
        assertThat(evaluation.passed()).isTrue();
    }

    @Test
    void failedRunSkipsJudgeAndCopiesRunError() throws Exception {
        EvalCase evalCase = new EvalCase("c5", "orders", "SELECT * FROM orders", 100, "INDEX",
                List.of(), 2.0, 1.0, null);

        Evaluation evaluation = scorer.evaluate(evalCase,
                run("FAILED", null, "Max steps exceeded (18)"));

        assertThat(evaluation.runSucceeded()).isFalse();
        assertThat(evaluation.passed()).isFalse();
        assertThat(evaluation.failureReason()).isEqualTo("Max steps exceeded (18)");
        assertThat(evaluation.measuredSpeedup()).isZero();
        verifyNoInteractions(judge);
    }

    private JsonNode answer(String type, String ddl) throws Exception {
        return mapper.readTree("""
                {
                  "summary": "missing index",
                  "root_cause": "full table scan",
                  "recommendation": {"type": "%s", "ddl": ["%s"]},
                  "evidence": [{"tool": "explain_query"}]
                }
                """.formatted(type, ddl));
    }

    private JsonNode rewriteAnswer(String sql) throws Exception {
        return mapper.readTree("""
                {
                  "summary": "deep pagination",
                  "root_cause": "large offset",
                  "recommendation": {"type": "REWRITE", "rewritten_sql": "%s"},
                  "evidence": [{"tool": "benchmark_query"}]
                }
                """.formatted(sql));
    }

    private ToolCallView validateToolCall(String ddl, double speedup) throws Exception {
        JsonNode result = mapper.readTree("""
                {"success": true, "data": {"appliedDdl": ["%s"], "speedup": %s}}
                """.formatted(ddl, speedup));
        return new ToolCallView(1L, 8, "validate_index", mapper.createObjectNode(), result,
                "SUCCEEDED", null, 4200, null);
    }

    private ToolCallView benchmarkToolCall(String sql, double medianMs) throws Exception {
        JsonNode arguments = mapper.readTree("{\"sql\": \"%s\"}".formatted(sql));
        JsonNode result = mapper.readTree("{\"success\": true, \"data\": {\"medianMs\": %s}}".formatted(medianMs));
        return new ToolCallView(2L, 9, "benchmark_query", arguments, result,
                "SUCCEEDED", null, 900, null);
    }

    private RunView run(String status, JsonNode result, ToolCallView... toolCalls) {
        return run(status, result, null, toolCalls);
    }

    private RunView run(String status, JsonNode result, String error, ToolCallView... toolCalls) {
        return new RunView("run-1", "mysql-diagnosis", "v2", "hash", "glm-4.6", status,
                "SUCCEEDED".equals(status) ? "DONE" : "FAILED", 12,
                mapper.createObjectNode(), result, error, 8000, 900, new BigDecimal("0.051234"),
                "2026-10-24 18:00:00", "2026-10-24 18:00:30", 30000,
                List.of(), List.of(toolCalls));
    }
}
