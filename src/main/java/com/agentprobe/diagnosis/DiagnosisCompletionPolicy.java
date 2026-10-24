package com.agentprobe.diagnosis;

import com.agentprobe.agent.AgentCompletionPolicy;
import com.agentprobe.agent.ToolCallRecord;
import com.agentprobe.agent.ToolCallRepository;
import com.agentprobe.agent.ToolCallStatus;
import com.agentprobe.tools.sql.DdlNormalizer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Component
public class DiagnosisCompletionPolicy implements AgentCompletionPolicy {

    private static final Set<String> TYPES = Set.of("INDEX", "REWRITE", "BOTH", "NONE");
    private static final double MIN_MEASURED_SPEEDUP = 1.2;

    private final ToolCallRepository toolCallRepository;
    private final ObjectMapper mapper;

    public DiagnosisCompletionPolicy(ToolCallRepository toolCallRepository, ObjectMapper mapper) {
        this.toolCallRepository = toolCallRepository;
        this.mapper = mapper;
    }

    @Override
    public CompletionResult check(String runId, JsonNode answer) {
        if (text(answer, "summary").isBlank()) {
            return CompletionResult.fail("summary is required");
        }
        if (text(answer, "root_cause").isBlank()) {
            return CompletionResult.fail("root_cause is required");
        }
        JsonNode recommendation = answer.path("recommendation");
        if (!recommendation.isObject()) {
            return CompletionResult.fail("recommendation must be an object");
        }
        String type = recommendation.path("type").asText("").toUpperCase(Locale.ROOT);
        if (!TYPES.contains(type)) {
            return CompletionResult.fail("recommendation.type must be INDEX, REWRITE, BOTH, or NONE");
        }
        JsonNode evidence = answer.path("evidence");
        if (!evidence.isArray() || evidence.isEmpty()) {
            return CompletionResult.fail("evidence must be a non-empty array");
        }

        if (type.equals("INDEX") || type.equals("BOTH")) {
            List<String> ddl = ddlList(recommendation);
            if (ddl.isEmpty()) {
                return CompletionResult.fail("recommendation.ddl is required for INDEX/BOTH");
            }
            Set<String> canonical = DdlNormalizer.canonicalSet(ddl);
            if (canonical.size() != ddl.size()) {
                return CompletionResult.fail(
                        "every recommended DDL must be a simple CREATE INDEX or ALTER TABLE ADD INDEX statement");
            }
            ValidationMatch match = findValidation(runId, canonical);
            if (match == null) {
                return CompletionResult.fail(
                        "no successful validate_index call matches the recommended DDL; measure that exact index first");
            }
            if (match.speedup() < MIN_MEASURED_SPEEDUP) {
                return CompletionResult.fail(String.format(
                        "the measured speedup %.2fx is below the %.1fx threshold; try a better index or rewrite",
                        match.speedup(), MIN_MEASURED_SPEEDUP));
            }
        }

        if (type.equals("REWRITE") || type.equals("BOTH")) {
            String rewritten = recommendation.path("rewritten_sql").asText("");
            if (rewritten.isBlank()) {
                return CompletionResult.fail("recommendation.rewritten_sql is required for REWRITE/BOTH");
            }
            if (!hasBenchmark(runId, rewritten)) {
                return CompletionResult.fail(
                        "no successful benchmark_query call matches the rewritten SQL; measure the rewrite first");
            }
        }

        return CompletionResult.pass();
    }

    private ValidationMatch findValidation(String runId, Set<String> answerKeys) {
        double best = 0;
        boolean matched = false;
        for (ToolCallRecord record : toolCallRepository
                .findByRunIdAndToolNameOrderByIdAsc(runId, "validate_index")) {
            if (record.getStatus() != ToolCallStatus.SUCCEEDED) {
                continue;
            }
            JsonNode result = read(record.getResultJson());
            if (result == null || !result.path("success").asBoolean(false)) {
                continue;
            }
            JsonNode data = result.path("data");
            List<String> applied = new ArrayList<>();
            data.path("appliedDdl").forEach(node -> applied.add(node.asText()));
            Set<String> appliedKeys = DdlNormalizer.canonicalSet(applied);
            if (appliedKeys.containsAll(answerKeys)) {
                matched = true;
                best = Math.max(best, data.path("speedup").asDouble(0));
            }
        }
        return matched ? new ValidationMatch(best) : null;
    }

    private boolean hasBenchmark(String runId, String rewrittenSql) {
        String target = normalizeSql(rewrittenSql);
        for (ToolCallRecord record : toolCallRepository
                .findByRunIdAndToolNameOrderByIdAsc(runId, "benchmark_query")) {
            if (record.getStatus() != ToolCallStatus.SUCCEEDED) {
                continue;
            }
            JsonNode arguments = read(record.getArgumentsJson());
            if (arguments == null) {
                continue;
            }
            String sql = arguments.path("sql").asText("");
            if (!normalizeSql(sql).equals(target)) {
                continue;
            }
            JsonNode result = read(record.getResultJson());
            if (result != null && result.path("success").asBoolean(false)) {
                return true;
            }
        }
        return false;
    }

    private List<String> ddlList(JsonNode recommendation) {
        JsonNode ddlNode = recommendation.path("ddl");
        List<String> result = new ArrayList<>();
        if (ddlNode.isArray()) {
            ddlNode.forEach(node -> {
                String value = node.asText("");
                if (!value.isBlank()) {
                    result.add(value);
                }
            });
        } else if (ddlNode.isTextual() && !ddlNode.asText().isBlank()) {
            result.add(ddlNode.asText());
        }
        return result;
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() ? value.asText().trim() : "";
    }

    private String normalizeSql(String sql) {
        if (sql == null) {
            return "";
        }
        String value = sql.replace("`", "")
                .replaceAll("\\s+", " ")
                .trim()
                .toLowerCase(Locale.ROOT);
        if (value.endsWith(";")) {
            value = value.substring(0, value.length() - 1).trim();
        }
        return value;
    }

    private JsonNode read(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }

    private record ValidationMatch(double speedup) {
    }
}
