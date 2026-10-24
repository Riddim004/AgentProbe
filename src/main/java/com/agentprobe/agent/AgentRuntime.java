package com.agentprobe.agent;

import com.agentprobe.config.PricingProperties;
import com.agentprobe.config.RuntimeProperties;
import com.agentprobe.llm.ChatModel;
import com.agentprobe.llm.JsonExtractor;
import com.agentprobe.llm.LlmMessage;
import com.agentprobe.llm.LlmRequest;
import com.agentprobe.llm.LlmResponse;
import com.agentprobe.llm.ToolCall;
import com.agentprobe.tool.ToolContext;
import com.agentprobe.tool.ToolExecutionService;
import com.agentprobe.tool.ToolRegistry;
import com.agentprobe.tool.ToolResult;
import com.agentprobe.web.dto.DoneEvent;
import com.agentprobe.web.dto.StatusEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class AgentRuntime {

    private static final Logger log = LoggerFactory.getLogger(AgentRuntime.class);

    private final AgentRunRepository runRepository;
    private final ToolCallRepository toolCallRepository;
    private final AgentDefinitionRegistry definitionRegistry;
    private final ChatModel chatModel;
    private final ToolRegistry toolRegistry;
    private final ToolExecutionService toolExecutionService;
    private final RunLeaseService leaseService;
    private final CheckpointService checkpointService;
    private final RunEventBus eventBus;
    private final RunViewMapper viewMapper;
    private final AgentCompletionPolicy completionPolicy;
    private final RuntimeProperties runtimeProperties;
    private final PricingProperties pricingProperties;
    private final InstanceId instanceId;
    private final ObjectMapper mapper;
    private final StringRedisTemplate redis;
    private final MeterRegistry meterRegistry;

    public AgentRuntime(AgentRunRepository runRepository,
                        ToolCallRepository toolCallRepository,
                        AgentDefinitionRegistry definitionRegistry,
                        ChatModel chatModel,
                        ToolRegistry toolRegistry,
                        ToolExecutionService toolExecutionService,
                        RunLeaseService leaseService,
                        CheckpointService checkpointService,
                        RunEventBus eventBus,
                        RunViewMapper viewMapper,
                        AgentCompletionPolicy completionPolicy,
                        RuntimeProperties runtimeProperties,
                        PricingProperties pricingProperties,
                        InstanceId instanceId,
                        ObjectMapper mapper,
                        StringRedisTemplate redis,
                        MeterRegistry meterRegistry) {
        this.runRepository = runRepository;
        this.toolCallRepository = toolCallRepository;
        this.definitionRegistry = definitionRegistry;
        this.chatModel = chatModel;
        this.toolRegistry = toolRegistry;
        this.toolExecutionService = toolExecutionService;
        this.leaseService = leaseService;
        this.checkpointService = checkpointService;
        this.eventBus = eventBus;
        this.viewMapper = viewMapper;
        this.completionPolicy = completionPolicy;
        this.runtimeProperties = runtimeProperties;
        this.pricingProperties = pricingProperties;
        this.instanceId = instanceId;
        this.mapper = mapper;
        this.redis = redis;
        this.meterRegistry = meterRegistry;
    }

    public void execute(String runId) {
        String owner = instanceId.value();
        if (!leaseService.tryAcquire(runId, owner)) {
            log.info("run {} is already leased by another worker", runId);
            return;
        }
        AgentRun run = runRepository.findById(runId).orElse(null);
        if (run == null || run.isTerminal()) {
            leaseService.release(runId, owner);
            return;
        }

        boolean resumed = run.getStepNo() > 0;
        try {
            run.setStatus(RunStatus.RUNNING);
            run.setLeaseOwner(owner);
            run.setLeaseUntil(Instant.now().plus(leaseService.leaseTtl()));
            run = checkpointService.save(run);
            publishStatus(run);
            if (resumed) {
                meterRegistry.counter("agent.runs.resumed").increment();
            }

            JsonNode input = mapper.readTree(run.getInputJson());
            AgentDefinition definition = definitionRegistry.get(run.getAgentName())
                    .definition(run.getPromptVersion(), run.getModel(), input);
            List<LlmMessage> messages = readMessages(run.getMessagesJson());
            if (messages.isEmpty()) {
                messages = new ArrayList<>();
                messages.add(LlmMessage.system(definition.systemPrompt()));
                messages.add(LlmMessage.user(definition.userPrompt()));
            }
            int stepNo = run.getStepNo();
            AgentState state = run.getState();
            int repairs = run.getRepairCount();

            while (true) {
                if (run.isTerminal()) {
                    return;
                }
                if (stepNo >= definition.maxSteps() && state != AgentState.FINAL) {
                    failRun(run, stepNo, "Max steps exceeded (" + definition.maxSteps() + ")");
                    return;
                }
                if (Boolean.TRUE.equals(redis.hasKey(cancelKey(runId)))) {
                    cancelRun(run, stepNo);
                    return;
                }
                if (Boolean.TRUE.equals(redis.hasKey(crashKey(runId)))) {
                    simulateCrash(run, owner);
                    return;
                }
                if (!leaseService.renew(runId, owner)) {
                    log.warn("lease lost for run {}", runId);
                    return;
                }
                run.setLeaseUntil(Instant.now().plus(leaseService.leaseTtl()));

                switch (state) {
                    case INIT, PLAN -> {
                        LlmResponse response = chatModel.chat(new LlmRequest(
                                definition.model(),
                                List.copyOf(messages),
                                toolRegistry.specs(definition.toolNames()),
                                definition.temperature(),
                                8192
                        ));
                        stepNo++;
                        messages.add(LlmMessage.assistant(response.content(), response.toolCalls()));
                        AgentStep step = new AgentStep();
                        step.setRunId(runId);
                        step.setStepNo(stepNo);
                        step.setState(AgentState.PLAN);
                        step.setModel(response.model());
                        step.setReasoning(response.reasoningContent());
                        step.setContent(response.content());
                        if (response.hasToolCalls()) {
                            step.setToolCallsJson(writeJson(response.toolCalls()));
                        }
                        step.setPromptTokens(response.usage().promptTokens());
                        step.setCompletionTokens(response.usage().completionTokens());
                        step.setLatencyMs((int) Math.min(Integer.MAX_VALUE, response.latencyMs()));
                        state = response.hasToolCalls() ? AgentState.ACT : AgentState.REFLECT;
                        accrueUsage(run, definition.model(), response);
                        run.setState(state);
                        run.setStepNo(stepNo);
                        run.setMessagesJson(writeJson(messages));
                        run = checkpointService.save(run, step);
                        publishStep(runId, step);
                        publishStatus(run);
                    }
                    case ACT -> {
                        List<ToolCall> calls = lastAssistantToolCalls(messages);
                        if (calls.isEmpty()) {
                            state = AgentState.REFLECT;
                            continue;
                        }
                        stepNo++;
                        long actStart = System.nanoTime();
                        ArrayNode observations = mapper.createArrayNode();
                        for (ToolCall call : calls) {
                            ToolContext context = new ToolContext(runId, stepNo, runId, input);
                            ToolResult result = toolExecutionService.execute(context, call);
                            messages.add(LlmMessage.tool(
                                    call.id(),
                                    call.function().name(),
                                    result.toLlmContent(mapper, runtimeProperties.maxToolOutputChars())
                            ));
                            ObjectNode observation = observations.addObject();
                            observation.put("tool", call.function().name());
                            observation.set("arguments", safeJson(call.function().arguments()));
                            observation.put("success", result.success());
                            if (result.data() != null) {
                                observation.set("data", result.data());
                            }
                            if (result.error() != null) {
                                observation.put("error", result.error());
                            }
                        }
                        AgentStep step = new AgentStep();
                        step.setRunId(runId);
                        step.setStepNo(stepNo);
                        step.setState(AgentState.ACT);
                        step.setToolCallsJson(writeJson(calls));
                        step.setObservationJson(writeJson(observations));
                        step.setLatencyMs((int) Math.min(Integer.MAX_VALUE,
                                (System.nanoTime() - actStart) / 1_000_000));
                        state = AgentState.REFLECT;
                        run.setState(state);
                        run.setStepNo(stepNo);
                        run.setMessagesJson(writeJson(messages));
                        run = checkpointService.save(run, step);
                        publishStep(runId, step);
                        publishStatus(run);
                    }
                    case REFLECT -> {
                        stepNo++;
                        Reflection reflection = reflect(run, definition, messages, stepNo);
                        AgentStep step = new AgentStep();
                        step.setRunId(runId);
                        step.setStepNo(stepNo);
                        step.setState(AgentState.REFLECT);
                        ObjectNode content = mapper.createObjectNode();
                        content.put("action", reflection.action().name());
                        content.put("reason", reflection.reason());
                        step.setContent(content.toString());
                        if (reflection.nudge() != null) {
                            messages.add(LlmMessage.user(reflection.nudge()));
                        }
                        if (reflection.action() == ReflectionAction.REPAIR) {
                            repairs++;
                        }
                        if (repairs > runtimeProperties.maxRepairs()) {
                            run.setRepairCount(repairs);
                            run.setStepNo(stepNo);
                            run.setMessagesJson(writeJson(messages));
                            step.setContent(content.toString());
                            run.setState(AgentState.FAILED);
                            run.setStatus(RunStatus.FAILED);
                            run.setErrorText("Repair limit exceeded: " + reflection.reason());
                            run = checkpointService.save(run, step);
                            publishStep(runId, step);
                            publishStatus(run);
                            publishDone(run);
                            meterRegistry.counter("agent.runs.failed").increment();
                            return;
                        }
                        state = reflection.action() == ReflectionAction.FINAL
                                ? AgentState.FINAL
                                : AgentState.PLAN;
                        run.setRepairCount(repairs);
                        run.setState(state);
                        run.setStepNo(stepNo);
                        run.setMessagesJson(writeJson(messages));
                        run = checkpointService.save(run, step);
                        publishStep(runId, step);
                        publishStatus(run);
                    }
                    case FINAL -> {
                        JsonNode answer = lastAssistantJson(messages);
                        if (answer == null) {
                            failRun(run, stepNo, "Final answer is missing or not valid JSON");
                            return;
                        }
                        stepNo++;
                        AgentStep step = new AgentStep();
                        step.setRunId(runId);
                        step.setStepNo(stepNo);
                        step.setState(AgentState.FINAL);
                        step.setContent(answer.toString());
                        run.setResultJson(answer.toString());
                        run.setStatus(RunStatus.SUCCEEDED);
                        run.setState(AgentState.DONE);
                        run.setStepNo(stepNo);
                        run.setMessagesJson(writeJson(messages));
                        run.setErrorText(null);
                        run = checkpointService.save(run, step);
                        publishStep(runId, step);
                        publishStatus(run);
                        publishDone(run);
                        meterRegistry.counter("agent.runs.completed").increment();
                        return;
                    }
                    case DONE, FAILED, CANCELLED -> {
                        return;
                    }
                }
            }
        } catch (OptimisticLockingFailureException e) {
            log.warn("optimistic lock conflict for run {}; another worker owns it", runId);
        } catch (Exception e) {
            log.error("run {} failed", runId, e);
            markFailed(runId, e);
        } finally {
            leaseService.release(runId, owner);
        }
    }

    private Reflection reflect(AgentRun run, AgentDefinition definition,
                               List<LlmMessage> messages, int stepNo) {
        LlmMessage lastAssistant = lastAssistant(messages);
        if (lastAssistant == null) {
            return new Reflection(ReflectionAction.CONTINUE, "no assistant message yet", "Continue the diagnosis.");
        }
        if (lastAssistant.toolCalls() != null && !lastAssistant.toolCalls().isEmpty()) {
            if (stepNo >= definition.maxSteps() - 2) {
                return new Reflection(ReflectionAction.CONTINUE, "near step limit",
                        "You are near the step limit. Use the evidence you already have and output the final JSON now.");
            }
            boolean hasMeasurement = !toolCallRepository
                    .findByRunIdAndToolNameOrderByIdAsc(run.getId(), "validate_index").isEmpty()
                    || !toolCallRepository
                    .findByRunIdAndToolNameOrderByIdAsc(run.getId(), "benchmark_query").isEmpty();
            if (!hasMeasurement && stepNo >= 4) {
                return new Reflection(ReflectionAction.CONTINUE, "no measured fix yet",
                        "You have not measured a candidate fix. Call validate_index for an index, or benchmark_query for a SQL rewrite, before you answer.");
            }
            return new Reflection(ReflectionAction.CONTINUE, "continue after tools", null);
        }
        try {
            JsonNode answer = JsonExtractor.parseObject(mapper, lastAssistant.content());
            AgentCompletionPolicy.CompletionResult result = completionPolicy.check(run.getId(), answer);
            if (result.ok()) {
                return new Reflection(ReflectionAction.FINAL, "completion policy passed", null);
            }
            return new Reflection(ReflectionAction.REPAIR, result.reason(),
                    "Your previous answer was rejected: " + result.reason()
                            + ". Fix it and output the final JSON again.");
        } catch (Exception e) {
            return new Reflection(ReflectionAction.REPAIR, e.getMessage(),
                    "Your previous answer was not valid JSON: " + e.getMessage()
                            + ". Output a single JSON object with the required schema.");
        }
    }

    private void failRun(AgentRun run, int stepNo, String message) {
        int failureStep = stepNo + 1;
        AgentStep step = new AgentStep();
        step.setRunId(run.getId());
        step.setStepNo(failureStep);
        step.setState(AgentState.FAILED);
        step.setContent(message);
        run.setStatus(RunStatus.FAILED);
        run.setState(AgentState.FAILED);
        run.setStepNo(failureStep);
        run.setErrorText(message);
        run = checkpointService.save(run, step);
        publishStep(run.getId(), step);
        publishStatus(run);
        publishDone(run);
        meterRegistry.counter("agent.runs.failed").increment();
        log.warn("run {} failed: {}", run.getId(), message);
    }

    private void cancelRun(AgentRun run, int stepNo) {
        int cancelStep = stepNo + 1;
        AgentStep step = new AgentStep();
        step.setRunId(run.getId());
        step.setStepNo(cancelStep);
        step.setState(AgentState.CANCELLED);
        step.setContent("Cancelled by user");
        run.setStatus(RunStatus.CANCELLED);
        run.setState(AgentState.CANCELLED);
        run.setStepNo(cancelStep);
        run.setErrorText("Cancelled by user");
        run = checkpointService.save(run, step);
        redis.delete(cancelKey(run.getId()));
        publishStep(run.getId(), step);
        publishStatus(run);
        publishDone(run);
        log.info("run {} cancelled", run.getId());
    }

    private void simulateCrash(AgentRun run, String owner) {
        redis.delete(crashKey(run.getId()));
        run.setLeaseUntil(Instant.now().minusSeconds(1));
        run.setLeaseOwner(null);
        run = checkpointService.save(run);
        leaseService.release(run.getId(), owner);
        eventBus.publish(run.getId(), "notice", Map.of(
                "message", "Simulated crash at step " + run.getStepNo()
                        + ". The recovery scheduler will resume from the last checkpoint."));
        publishStatus(run);
        log.info("simulated crash for run {} at step {}", run.getId(), run.getStepNo());
    }

    private void markFailed(String runId, Exception error) {
        try {
            AgentRun run = runRepository.findById(runId).orElse(null);
            if (run == null || run.isTerminal()) {
                return;
            }
            int stepNo = run.getStepNo() + 1;
            AgentStep step = new AgentStep();
            step.setRunId(runId);
            step.setStepNo(stepNo);
            step.setState(AgentState.FAILED);
            String message = error.getClass().getSimpleName() + ": " + error.getMessage();
            step.setContent(message);
            run.setStatus(RunStatus.FAILED);
            run.setState(AgentState.FAILED);
            run.setStepNo(stepNo);
            run.setErrorText(message.length() > 2000 ? message.substring(0, 2000) : message);
            run = checkpointService.save(run, step);
            publishStep(runId, step);
            publishStatus(run);
            publishDone(run);
            meterRegistry.counter("agent.runs.failed").increment();
        } catch (Exception e) {
            log.error("failed to persist failure for run {}", runId, e);
        }
    }

    private LlmMessage lastAssistant(List<LlmMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            LlmMessage message = messages.get(i);
            if ("assistant".equals(message.role())) {
                return message;
            }
        }
        return null;
    }

    private List<ToolCall> lastAssistantToolCalls(List<LlmMessage> messages) {
        LlmMessage assistant = lastAssistant(messages);
        if (assistant == null || assistant.toolCalls() == null) {
            return List.of();
        }
        return assistant.toolCalls();
    }

    private JsonNode lastAssistantJson(List<LlmMessage> messages) {
        LlmMessage assistant = lastAssistant(messages);
        if (assistant == null || (assistant.toolCalls() != null && !assistant.toolCalls().isEmpty())) {
            return null;
        }
        if (assistant.content() == null || assistant.content().isBlank()) {
            return null;
        }
        try {
            return JsonExtractor.parseObject(mapper, assistant.content());
        } catch (Exception e) {
            return null;
        }
    }

    private void accrueUsage(AgentRun run, String model, LlmResponse response) {
        LlmResponse.Usage usage = response.usage() == null ? LlmResponse.Usage.empty() : response.usage();
        run.setTotalPromptTokens(run.getTotalPromptTokens() + usage.promptTokens());
        run.setTotalCompletionTokens(run.getTotalCompletionTokens() + usage.completionTokens());
        BigDecimal cost = pricingProperties.estimate(model, usage.promptTokens(), usage.completionTokens());
        BigDecimal current = run.getEstimatedCost() == null ? BigDecimal.ZERO : run.getEstimatedCost();
        run.setEstimatedCost(current.add(cost));
    }

    private List<LlmMessage> readMessages(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            List<LlmMessage> messages = mapper.readValue(json, new TypeReference<>() {
            });
            return new ArrayList<>(messages);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read messages checkpoint: " + e.getMessage(), e);
        }
    }

    private String writeJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize checkpoint: " + e.getMessage(), e);
        }
    }

    private JsonNode safeJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return mapper.createObjectNode();
        }
        try {
            return mapper.readTree(raw);
        } catch (Exception e) {
            return mapper.getNodeFactory().textNode(raw);
        }
    }

    private void publishStatus(AgentRun run) {
        eventBus.publish(run.getId(), "status", new StatusEvent(
                run.getId(), run.getStatus().name(), run.getState().name(), run.getStepNo()));
    }

    private void publishStep(String runId, AgentStep step) {
        eventBus.publish(runId, "step", viewMapper.toStepView(step));
    }

    private void publishDone(AgentRun run) {
        JsonNode result = null;
        if (run.getResultJson() != null && !run.getResultJson().isBlank()) {
            try {
                result = mapper.readTree(run.getResultJson());
            } catch (Exception ignored) {
                result = null;
            }
        }
        eventBus.complete(run.getId(), "done", new DoneEvent(
                run.getId(), run.getStatus().name(), result, run.getErrorText()));
    }

    private String cancelKey(String runId) {
        return "agent:cancel:" + runId;
    }

    private String crashKey(String runId) {
        return "agent:chaos:crash:" + runId;
    }

    private enum ReflectionAction {
        CONTINUE,
        REPAIR,
        FINAL
    }

    private record Reflection(ReflectionAction action, String reason, String nudge) {
    }
}
