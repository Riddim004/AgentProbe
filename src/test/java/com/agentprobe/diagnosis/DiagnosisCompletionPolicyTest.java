package com.agentprobe.diagnosis;

import com.agentprobe.agent.AgentCompletionPolicy;
import com.agentprobe.agent.ToolCallRecord;
import com.agentprobe.agent.ToolCallRepository;
import com.agentprobe.agent.ToolCallStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DiagnosisCompletionPolicyTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private ToolCallRepository repository;
    private DiagnosisCompletionPolicy policy;

    @BeforeEach
    void setUp() {
        repository = mock(ToolCallRepository.class);
        lenient().when(repository.findByRunIdAndToolNameOrderByIdAsc("r1", "validate_index"))
                .thenReturn(List.of());
        lenient().when(repository.findByRunIdAndToolNameOrderByIdAsc("r1", "benchmark_query"))
                .thenReturn(List.of());
        policy = new DiagnosisCompletionPolicy(repository, mapper);
    }

    @Test
    void passesIndexRecommendationBackedByMatchingValidation() throws Exception {
        when(repository.findByRunIdAndToolNameOrderByIdAsc("r1", "validate_index"))
                .thenReturn(List.of(validateRecord(
                        "CREATE INDEX idx_orders_user ON orders(user_id)", 14.2)));

        AgentCompletionPolicy.CompletionResult result = policy.check("r1",
                indexAnswer("CREATE INDEX idx_orders_user ON orders(user_id)"));

        assertThat(result.ok()).isTrue();
    }

    @Test
    void rejectsIndexWithoutMatchingValidation() throws Exception {
        AgentCompletionPolicy.CompletionResult result = policy.check("r1",
                indexAnswer("CREATE INDEX idx_orders_user ON orders(user_id)"));

        assertThat(result.ok()).isFalse();
        assertThat(result.reason()).contains("no successful validate_index");
    }

    @Test
    void rejectsValidationBelowMinimumSpeedup() throws Exception {
        when(repository.findByRunIdAndToolNameOrderByIdAsc("r1", "validate_index"))
                .thenReturn(List.of(validateRecord(
                        "CREATE INDEX idx_orders_user ON orders(user_id)", 1.05)));

        AgentCompletionPolicy.CompletionResult result = policy.check("r1",
                indexAnswer("CREATE INDEX idx_orders_user ON orders(user_id)"));

        assertThat(result.ok()).isFalse();
        assertThat(result.reason()).contains("below the 1.2x threshold");
    }

    @Test
    void rejectsAnswerWithoutSummary() throws Exception {
        JsonNode answer = mapper.readTree("""
                {
                  "root_cause": "full scan",
                  "recommendation": {"type": "NONE"},
                  "evidence": [{"tool": "explain_query"}]
                }
                """);

        AgentCompletionPolicy.CompletionResult result = policy.check("r1", answer);

        assertThat(result.ok()).isFalse();
        assertThat(result.reason()).contains("summary");
    }

    @Test
    void rejectsRewriteWithoutBenchmark() throws Exception {
        JsonNode answer = mapper.readTree("""
                {
                  "summary": "rewrite pagination",
                  "root_cause": "large offset",
                  "recommendation": {"type": "REWRITE", "rewritten_sql": "SELECT id FROM orders LIMIT 20"},
                  "evidence": [{"tool": "explain_query"}]
                }
                """);

        AgentCompletionPolicy.CompletionResult result = policy.check("r1", answer);

        assertThat(result.ok()).isFalse();
        assertThat(result.reason()).contains("no successful benchmark_query");
    }

    @Test
    void passesRewriteBackedByBenchmark() throws Exception {
        when(repository.findByRunIdAndToolNameOrderByIdAsc("r1", "benchmark_query"))
                .thenReturn(List.of(benchmarkRecord("SELECT id FROM orders LIMIT 20")));

        JsonNode answer = mapper.readTree("""
                {
                  "summary": "rewrite pagination",
                  "root_cause": "large offset",
                  "recommendation": {"type": "REWRITE", "rewritten_sql": "SELECT id FROM orders LIMIT 20"},
                  "evidence": [{"tool": "benchmark_query"}]
                }
                """);

        AgentCompletionPolicy.CompletionResult result = policy.check("r1", answer);

        assertThat(result.ok()).isTrue();
    }

    private JsonNode indexAnswer(String ddl) throws Exception {
        return mapper.readTree("""
                {
                  "summary": "missing index",
                  "root_cause": "full table scan",
                  "recommendation": {"type": "INDEX", "ddl": ["%s"]},
                  "evidence": [{"tool": "explain_query"}, {"tool": "validate_index"}]
                }
                """.formatted(ddl));
    }

    private ToolCallRecord validateRecord(String ddl, double speedup) throws Exception {
        ToolCallRecord record = new ToolCallRecord();
        record.setRunId("r1");
        record.setStepNo(8);
        record.setToolName("validate_index");
        record.setStatus(ToolCallStatus.SUCCEEDED);
        record.setArgumentsJson("{\"ddl\": [\"" + ddl + "\"]}");
        record.setResultJson(mapper.writeValueAsString(mapper.readTree("""
                {"success": true, "data": {"appliedDdl": ["%s"], "speedup": %s}}
                """.formatted(ddl, speedup))));
        return record;
    }

    private ToolCallRecord benchmarkRecord(String sql) throws Exception {
        ToolCallRecord record = new ToolCallRecord();
        record.setRunId("r1");
        record.setStepNo(9);
        record.setToolName("benchmark_query");
        record.setStatus(ToolCallStatus.SUCCEEDED);
        record.setArgumentsJson(mapper.writeValueAsString(mapper.readTree(
                "{\"sql\": \"" + sql + "\"}")));
        record.setResultJson("{\"success\": true, \"data\": {\"medianMs\": 12.0}}");
        return record;
    }
}
