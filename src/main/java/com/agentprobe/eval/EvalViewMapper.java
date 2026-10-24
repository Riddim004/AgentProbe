package com.agentprobe.eval;

import com.agentprobe.web.dto.EvalCaseResultView;
import com.agentprobe.web.dto.EvalComparisonView;
import com.agentprobe.web.dto.EvalGateResult;
import com.agentprobe.web.dto.EvalSummaryView;
import com.agentprobe.web.dto.EvalView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Component
public class EvalViewMapper {

    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final ObjectMapper mapper;

    public EvalViewMapper(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public EvalView toView(EvalRun run, List<EvalCaseResult> results) {
        return new EvalView(
                run.getId(),
                run.getDatasetVersion(),
                run.getPromptVersion(),
                run.getModel(),
                run.getStatus().name(),
                run.getCasesTotal(),
                run.getCasesPassed(),
                metrics(run),
                run.getBaselineId(),
                time(run.getStartedAt()),
                time(run.getFinishedAt()),
                time(run.getCreatedAt()),
                results.stream().map(this::toResultView).toList()
        );
    }

    public EvalSummaryView toSummary(EvalRun run) {
        return new EvalSummaryView(
                run.getId(),
                run.getStatus().name(),
                run.getDatasetVersion(),
                run.getPromptVersion(),
                run.getModel(),
                run.getCasesTotal(),
                run.getCasesPassed(),
                passRate(run),
                metric(run, "avgSpeedup"),
                time(run.getCreatedAt())
        );
    }

    public EvalCaseResultView toResultView(EvalCaseResult result) {
        return new EvalCaseResultView(
                result.getCaseId(),
                result.getRunId(),
                result.isPassed(),
                result.getScore(),
                result.getSpeedup(),
                result.getLatencyMs(),
                result.getPromptTokens(),
                result.getCompletionTokens(),
                result.getJudgeScore(),
                result.getEstimatedCost(),
                result.getFailureReason(),
                json(result.getChecksJson())
        );
    }

    public EvalComparisonView toComparison(EvalRun current, EvalRun baseline, double threshold) {
        double currentPassRate = passRate(current);
        double baselinePassRate = baseline == null ? 0 : passRate(baseline);
        double currentCost = metric(current, "totalEstimatedCost");
        double baselineCost = baseline == null ? 0 : metric(baseline, "totalEstimatedCost");
        double currentLatency = metric(current, "avgLatencyMs");
        double baselineLatency = baseline == null ? 0 : metric(baseline, "avgLatencyMs");
        boolean regression = baseline != null && currentPassRate < baselinePassRate - threshold;
        return new EvalComparisonView(
                current.getId(),
                baseline == null ? null : baseline.getId(),
                round(currentPassRate),
                round(baselinePassRate),
                round(currentPassRate - baselinePassRate),
                round(currentCost),
                round(baselineCost),
                round(currentCost - baselineCost),
                round(currentLatency),
                round(baselineLatency),
                round(currentLatency - baselineLatency),
                regression,
                threshold
        );
    }

    public EvalGateResult toGate(EvalRun current, EvalRun baseline, double threshold) {
        double currentPassRate = passRate(current);
        double baselinePassRate = baseline == null ? 0 : passRate(baseline);
        if (baseline == null) {
            return new EvalGateResult(current.getId(), null, true, "no baseline configured",
                    round(currentPassRate), 0, threshold);
        }
        boolean regression = currentPassRate < baselinePassRate - threshold;
        String reason = regression
                ? String.format("pass rate dropped from %.1f%% to %.1f%% (threshold %.1f%%)",
                baselinePassRate * 100, currentPassRate * 100, threshold * 100)
                : "pass rate did not regress";
        return new EvalGateResult(current.getId(), baseline.getId(), !regression, reason,
                round(currentPassRate), round(baselinePassRate), threshold);
    }

    public JsonNode metrics(EvalRun run) {
        return json(run.getMetricsJson());
    }

    public double passRate(EvalRun run) {
        JsonNode metrics = metrics(run);
        if (metrics != null && metrics.hasNonNull("passRate")) {
            return metrics.get("passRate").asDouble();
        }
        return run.getCasesTotal() == 0 ? 0 : (double) run.getCasesPassed() / run.getCasesTotal();
    }

    public double metric(EvalRun run, String field) {
        JsonNode metrics = metrics(run);
        return metrics == null ? 0 : metrics.path(field).asDouble(0);
    }

    private JsonNode json(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(raw);
        } catch (Exception e) {
            return mapper.getNodeFactory().textNode(raw);
        }
    }

    private String time(Instant instant) {
        return instant == null ? null : TIME_FORMAT.format(instant);
    }

    private double round(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }
}
