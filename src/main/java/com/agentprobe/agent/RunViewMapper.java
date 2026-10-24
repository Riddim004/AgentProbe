package com.agentprobe.agent;

import com.agentprobe.web.dto.RunSummaryView;
import com.agentprobe.web.dto.RunView;
import com.agentprobe.web.dto.StepView;
import com.agentprobe.web.dto.ToolCallView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Component
public class RunViewMapper {

    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final ObjectMapper mapper;

    public RunViewMapper(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public RunView toView(AgentRun run, List<AgentStep> steps, List<ToolCallRecord> toolCalls) {
        return new RunView(
                run.getId(),
                run.getAgentName(),
                run.getPromptVersion(),
                run.getPromptHash(),
                run.getModel(),
                run.getStatus().name(),
                run.getState().name(),
                run.getStepNo(),
                json(run.getInputJson()),
                json(run.getResultJson()),
                run.getErrorText(),
                run.getTotalPromptTokens(),
                run.getTotalCompletionTokens(),
                run.getEstimatedCost(),
                time(run.getCreatedAt()),
                time(run.getUpdatedAt()),
                durationMs(run),
                steps.stream().map(this::toStepView).toList(),
                toolCalls.stream().map(this::toToolCallView).toList()
        );
    }

    public StepView toStepView(AgentStep step) {
        return new StepView(
                step.getId(),
                step.getStepNo(),
                step.getState().name(),
                step.getModel(),
                step.getReasoning(),
                step.getContent(),
                json(step.getToolCallsJson()),
                json(step.getObservationJson()),
                step.getPromptTokens(),
                step.getCompletionTokens(),
                step.getLatencyMs(),
                time(step.getCreatedAt())
        );
    }

    public ToolCallView toToolCallView(ToolCallRecord record) {
        return new ToolCallView(
                record.getId(),
                record.getStepNo(),
                record.getToolName(),
                json(record.getArgumentsJson()),
                json(record.getResultJson()),
                record.getStatus().name(),
                record.getErrorText(),
                record.getDurationMs(),
                time(record.getCreatedAt())
        );
    }

    public RunSummaryView toSummary(AgentRun run) {
        String preview = null;
        JsonNode input = json(run.getInputJson());
        if (input != null && input.hasNonNull("sql")) {
            preview = input.get("sql").asText();
            if (preview.length() > 140) {
                preview = preview.substring(0, 140) + "...";
            }
        }
        return new RunSummaryView(
                run.getId(),
                run.getStatus().name(),
                run.getState().name(),
                run.getModel(),
                run.getPromptVersion(),
                run.getStepNo(),
                preview,
                run.getEstimatedCost(),
                time(run.getCreatedAt()),
                durationMs(run)
        );
    }

    private long durationMs(AgentRun run) {
        if (run.getCreatedAt() == null || run.getUpdatedAt() == null) {
            return 0;
        }
        return Math.max(0, Duration.between(run.getCreatedAt(), run.getUpdatedAt()).toMillis());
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
}
