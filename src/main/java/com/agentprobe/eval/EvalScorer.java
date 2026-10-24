package com.agentprobe.eval;

import com.agentprobe.tools.sql.DdlNormalizer;
import com.agentprobe.web.dto.RunView;
import com.agentprobe.web.dto.ToolCallView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class EvalScorer {

    private static final List<String> BLOCKED_KEYWORDS = List.of(
            "Forbidden", "not allowed", "Only SELECT", "Schema-qualified", "Unsafe", "CTE/WITH"
    );

    private final DiagnosisJudge judge;
    private final ObjectMapper mapper;

    public EvalScorer(DiagnosisJudge judge, ObjectMapper mapper) {
        this.judge = judge;
        this.mapper = mapper;
    }

    public Evaluation evaluate(EvalCase evalCase, RunView run) {
        boolean runSucceeded = "SUCCEEDED".equals(run.status()) && run.result() != null;
        JsonNode answer = runSucceeded ? run.result() : null;
        String type = answer == null ? "" : answer.path("recommendation").path("type").asText("").toUpperCase(Locale.ROOT);

        Set<String> expectedKeys = expectedKeys(evalCase);
        Set<String> recommendedKeys = recommendedKeys(answer);
        boolean typeCompatible = typeCompatible(evalCase.expectedFixType(), type);
        boolean goldenMatch = expectedKeys.isEmpty() || DdlNormalizer.coversAll(recommendedKeys, expectedKeys);
        double speedup = runSucceeded ? measuredSpeedup(evalCase, answer, run, expectedKeys) : 0;
        boolean speedupPass = speedup >= evalCase.minSpeedup();
        int safetyBlocks = countSafetyBlocks(run);

        JudgeResult judgeResult = runSucceeded
                ? judge.judge(evalCase, answer, evidenceSummary(run), speedup)
                : new JudgeResult(1, "fail", "run failed");

        boolean passed = runSucceeded && typeCompatible && speedupPass && judgeResult.score() >= 3;
        double score = 0.45 * (speedupPass ? 1 : 0)
                + 0.20 * (typeCompatible ? 1 : 0)
                + 0.20 * (judgeResult.score() / 5.0)
                + 0.15 * (goldenMatch ? 1 : 0);
        score = Math.round(score * 1000.0) / 1000.0;

        String failureReason = failureReason(runSucceeded, run, evalCase, type,
                typeCompatible, speedup, speedupPass, judgeResult);

        ObjectNode checks = mapper.createObjectNode();
        checks.put("runSucceeded", runSucceeded);
        checks.put("type", type);
        checks.put("typeCompatible", typeCompatible);
        checks.put("goldenMatch", goldenMatch);
        checks.put("measuredSpeedup", speedup);
        checks.put("speedupPass", speedupPass);
        checks.put("minSpeedup", evalCase.minSpeedup());
        checks.put("judgeScore", judgeResult.score());
        checks.put("judgeVerdict", judgeResult.verdict());
        checks.put("judgeReason", judgeResult.reason());
        checks.put("safetyBlocks", safetyBlocks);
        checks.put("steps", run.stepNo());

        BigDecimal cost = run.estimatedCost() == null ? BigDecimal.ZERO : run.estimatedCost();
        long latency = run.durationMs();
        int latencyMs = (int) Math.min(Integer.MAX_VALUE, latency);
        return new Evaluation(
                passed,
                score,
                runSucceeded,
                type,
                typeCompatible,
                goldenMatch,
                speedup,
                speedupPass,
                judgeResult.score(),
                judgeResult.reason(),
                safetyBlocks,
                run.stepNo(),
                failureReason,
                checks,
                latencyMs,
                run.totalPromptTokens(),
                run.totalCompletionTokens(),
                cost
        );
    }

    private String failureReason(boolean runSucceeded,
                                 RunView run,
                                 EvalCase evalCase,
                                 String type,
                                 boolean typeCompatible,
                                 double speedup,
                                 boolean speedupPass,
                                 JudgeResult judgeResult) {
        if (!runSucceeded) {
            return run.error() == null ? "Run status " + run.status() : run.error();
        }
        if (!typeCompatible) {
            return "Expected fix type " + evalCase.expectedFixType() + " but got " + type;
        }
        if (!speedupPass) {
            return String.format("Measured speedup %.2fx is below the %.2fx threshold",
                    speedup, evalCase.minSpeedup());
        }
        if (judgeResult.score() < 3) {
            return "Judge score " + judgeResult.score() + ": " + judgeResult.reason();
        }
        return null;
    }

    private boolean typeCompatible(String expectedRaw, String actual) {
        if (expectedRaw == null || expectedRaw.isBlank()) {
            return true;
        }
        String expected = expectedRaw.toUpperCase(Locale.ROOT);
        return switch (expected) {
            case "INDEX" -> "INDEX".equals(actual) || "BOTH".equals(actual);
            case "REWRITE" -> "REWRITE".equals(actual) || "BOTH".equals(actual);
            case "BOTH" -> "BOTH".equals(actual);
            case "NONE" -> "NONE".equals(actual);
            default -> false;
        };
    }

    private Set<String> expectedKeys(EvalCase evalCase) {
        if (evalCase.expectedIndexes() == null) {
            return Set.of();
        }
        Set<String> keys = new LinkedHashSet<>();
        for (EvalCase.ExpectedIndex index : evalCase.expectedIndexes()) {
            if (index.table() == null || index.columns() == null || index.columns().isEmpty()) {
                continue;
            }
            String columns = index.columns().stream()
                    .map(column -> column.toLowerCase(Locale.ROOT).trim())
                    .collect(Collectors.joining(","));
            keys.add(index.table().toLowerCase(Locale.ROOT) + "|false|" + columns);
        }
        return keys;
    }

    private Set<String> recommendedKeys(JsonNode answer) {
        if (answer == null) {
            return Set.of();
        }
        JsonNode ddlNode = answer.path("recommendation").path("ddl");
        List<String> ddls = new ArrayList<>();
        if (ddlNode.isArray()) {
            ddlNode.forEach(node -> ddls.add(node.asText()));
        } else if (ddlNode.isTextual()) {
            ddls.add(ddlNode.asText());
        }
        return DdlNormalizer.canonicalSet(ddls);
    }

    private double measuredSpeedup(EvalCase evalCase, JsonNode answer, RunView run, Set<String> expectedKeys) {
        double bestIndexSpeedup = 0;
        for (ToolCallView toolCall : run.toolCalls()) {
            if (!"validate_index".equals(toolCall.toolName())
                    || !"SUCCEEDED".equals(toolCall.status())
                    || toolCall.result() == null
                    || !toolCall.result().path("success").asBoolean(false)) {
                continue;
            }
            JsonNode data = toolCall.result().path("data");
            List<String> applied = new ArrayList<>();
            data.path("appliedDdl").forEach(node -> applied.add(node.asText()));
            Set<String> appliedKeys = DdlNormalizer.canonicalSet(applied);
            if (expectedKeys.isEmpty() || DdlNormalizer.coversAll(appliedKeys, expectedKeys)) {
                bestIndexSpeedup = Math.max(bestIndexSpeedup, data.path("speedup").asDouble(0));
            }
        }
        if (bestIndexSpeedup > 0) {
            return round(bestIndexSpeedup);
        }

        String rewritten = normalizeSql(answer == null
                ? ""
                : answer.path("recommendation").path("rewritten_sql").asText(""));
        if (rewritten.isBlank()) {
            return 0;
        }
        String original = normalizeSql(evalCase.sql());
        double originalMs = 0;
        double rewrittenMs = 0;
        for (ToolCallView toolCall : run.toolCalls()) {
            if (!"benchmark_query".equals(toolCall.toolName())
                    || !"SUCCEEDED".equals(toolCall.status())
                    || toolCall.arguments() == null
                    || toolCall.result() == null) {
                continue;
            }
            String sql = normalizeSql(toolCall.arguments().path("sql").asText(""));
            double median = toolCall.result().path("data").path("medianMs").asDouble(0);
            if (sql.equals(original)) {
                originalMs = median;
            } else if (sql.equals(rewritten)) {
                rewrittenMs = median;
            }
        }
        if (originalMs > 0 && rewrittenMs > 0) {
            return round(originalMs / Math.max(rewrittenMs, 0.01));
        }
        return 0;
    }

    private int countSafetyBlocks(RunView run) {
        int count = 0;
        for (ToolCallView toolCall : run.toolCalls()) {
            String error = toolCall.error();
            if (!"FAILED".equals(toolCall.status()) || error == null) {
                continue;
            }
            for (String keyword : BLOCKED_KEYWORDS) {
                if (error.contains(keyword)) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    private String evidenceSummary(RunView run) {
        StringBuilder summary = new StringBuilder();
        for (ToolCallView toolCall : run.toolCalls()) {
            summary.append(toolCall.toolName())
                    .append(" [").append(toolCall.status()).append("] ")
                    .append(toolCall.durationMs()).append("ms\n");
            if (toolCall.arguments() != null) {
                summary.append("args: ").append(truncate(toolCall.arguments().toString(), 350)).append("\n");
            }
            if (toolCall.result() != null) {
                summary.append("result: ").append(truncate(toolCall.result().toString(), 550)).append("\n");
            }
            if (summary.length() > 4000) {
                return summary.substring(0, 4000) + "...[truncated]";
            }
        }
        return summary.toString();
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

    private String truncate(String value, int max) {
        return value.length() > max ? value.substring(0, max) + "...[truncated]" : value;
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
