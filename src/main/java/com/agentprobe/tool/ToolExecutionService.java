package com.agentprobe.tool;

import com.agentprobe.agent.ToolCallRecord;
import com.agentprobe.agent.ToolCallRepository;
import com.agentprobe.agent.ToolCallStatus;
import com.agentprobe.llm.ToolCall;
import com.agentprobe.util.Hashes;
import com.agentprobe.util.JsonCanonicalizer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class ToolExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutionService.class);
    private static final long STALE_RUNNING_SECONDS = 120;

    private final ToolRegistry registry;
    private final ToolCallRepository repository;
    private final ObjectMapper mapper;
    private final MeterRegistry meterRegistry;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ToolExecutionService(ToolRegistry registry,
                                ToolCallRepository repository,
                                ObjectMapper mapper,
                                MeterRegistry meterRegistry) {
        this.registry = registry;
        this.repository = repository;
        this.mapper = mapper;
        this.meterRegistry = meterRegistry;
    }

    public ToolResult execute(ToolContext context, ToolCall call) {
        AgentTool tool;
        try {
            tool = registry.get(call.function().name());
        } catch (IllegalArgumentException e) {
            return ToolResult.error("Unknown tool: " + call.function().name());
        }

        JsonNode arguments;
        try {
            String raw = call.function().arguments();
            arguments = mapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
        } catch (Exception e) {
            return ToolResult.error("Invalid tool arguments JSON: " + e.getMessage());
        }

        String idempotencyKey = idempotencyKey(context, tool.name(), arguments);
        Optional<ToolCallRecord> existing = repository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            ToolCallRecord record = existing.get();
            if (record.getStatus() == ToolCallStatus.SUCCEEDED) {
                return parseStored(record);
            }
            if (record.getStatus() == ToolCallStatus.RUNNING && !isStale(record)) {
                return ToolResult.error("Tool call is already running for these arguments");
            }
            record.setStatus(ToolCallStatus.RUNNING);
            record.setErrorText(null);
            record.setDurationMs(0);
            repository.save(record);
            return runAndRecord(tool, context, arguments, record);
        }

        ToolCallRecord record = new ToolCallRecord();
        record.setRunId(context.runId());
        record.setStepNo(context.stepNo());
        record.setToolName(tool.name());
        record.setArgumentsJson(arguments.toString());
        record.setStatus(ToolCallStatus.RUNNING);
        record.setIdempotencyKey(idempotencyKey);
        try {
            repository.saveAndFlush(record);
        } catch (DataIntegrityViolationException e) {
            ToolCallRecord concurrent = repository.findByIdempotencyKey(idempotencyKey).orElse(null);
            if (concurrent != null && concurrent.getStatus() == ToolCallStatus.SUCCEEDED) {
                return parseStored(concurrent);
            }
            return ToolResult.error("Tool call is already running for these arguments");
        }
        return runAndRecord(tool, context, arguments, record);
    }

    private ToolResult runAndRecord(AgentTool tool, ToolContext context, JsonNode arguments, ToolCallRecord record) {
        long start = System.nanoTime();
        ToolResult result;
        Future<ToolResult> future = null;
        try {
            future = executor.submit(() -> tool.execute(context, arguments));
            result = future.get(tool.timeoutSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            if (future != null) {
                future.cancel(true);
            }
            result = ToolResult.error("Tool timed out after " + tool.timeoutSeconds() + " seconds");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            result = ToolResult.error(rootMessage(cause));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result = ToolResult.error("Tool execution interrupted");
        } catch (Exception e) {
            result = ToolResult.error(rootMessage(e));
        }

        long durationMs = (System.nanoTime() - start) / 1_000_000;
        ToolResult finalResult = new ToolResult(result.success(), result.data(), result.error(), durationMs);
        record.setStatus(finalResult.success() ? ToolCallStatus.SUCCEEDED : ToolCallStatus.FAILED);
        record.setResultJson(finalResult.toStorageJson(mapper));
        record.setErrorText(finalResult.error());
        record.setDurationMs((int) Math.min(Integer.MAX_VALUE, durationMs));
        repository.save(record);

        meterRegistry.counter("agent.tool.calls",
                "tool", tool.name(),
                "status", finalResult.success() ? "success" : "error").increment();
        meterRegistry.timer("agent.tool.duration", "tool", tool.name())
                .record(durationMs, TimeUnit.MILLISECONDS);
        log.info("tool={} runId={} step={} success={} durationMs={}",
                tool.name(), context.runId(), context.stepNo(), finalResult.success(), durationMs);
        return finalResult;
    }

    private String idempotencyKey(ToolContext context, String toolName, JsonNode arguments) {
        String canonical = JsonCanonicalizer.canonical(arguments);
        return Hashes.sha256Hex(context.runId() + "|" + toolName + "|" + canonical);
    }

    private boolean isStale(ToolCallRecord record) {
        return record.getCreatedAt() == null
                || record.getCreatedAt().isBefore(Instant.now().minusSeconds(STALE_RUNNING_SECONDS));
    }

    private ToolResult parseStored(ToolCallRecord record) {
        if (record.getResultJson() == null) {
            return ToolResult.error("Stored tool result is missing");
        }
        try {
            return mapper.readValue(record.getResultJson(), ToolResult.class);
        } catch (Exception e) {
            return ToolResult.error("Cannot read stored tool result: " + e.getMessage());
        }
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
