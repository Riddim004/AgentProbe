package com.agentprobe.agent;

import com.agentprobe.llm.LlmMessage;
import com.agentprobe.web.ApiException;
import com.agentprobe.web.dto.CreateRunRequest;
import com.agentprobe.web.dto.DashboardStats;
import com.agentprobe.web.dto.DoneEvent;
import com.agentprobe.web.dto.RunSummaryView;
import com.agentprobe.web.dto.RunView;
import com.agentprobe.web.dto.StatusEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class RunService {

    private static final Logger log = LoggerFactory.getLogger(RunService.class);

    private final AgentRunRepository runRepository;
    private final AgentStepRepository stepRepository;
    private final ToolCallRepository toolCallRepository;
    private final AgentDefinitionRegistry definitionRegistry;
    private final RunWorker runWorker;
    private final RunViewMapper viewMapper;
    private final RunLeaseService leaseService;
    private final RunEventBus eventBus;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public RunService(AgentRunRepository runRepository,
                      AgentStepRepository stepRepository,
                      ToolCallRepository toolCallRepository,
                      AgentDefinitionRegistry definitionRegistry,
                      RunWorker runWorker,
                      RunViewMapper viewMapper,
                      RunLeaseService leaseService,
                      RunEventBus eventBus,
                      StringRedisTemplate redis,
                      ObjectMapper mapper) {
        this.runRepository = runRepository;
        this.stepRepository = stepRepository;
        this.toolCallRepository = toolCallRepository;
        this.definitionRegistry = definitionRegistry;
        this.runWorker = runWorker;
        this.viewMapper = viewMapper;
        this.leaseService = leaseService;
        this.eventBus = eventBus;
        this.redis = redis;
        this.mapper = mapper;
    }

    public RunView create(CreateRunRequest request) {
        AgentDefinition definition = definitionRegistry.get(request.agent())
                .definition(request.promptVersion(), request.model(), request.input());

        AgentRun run = new AgentRun();
        run.setId(UUID.randomUUID().toString());
        run.setAgentName(definition.name());
        run.setPromptVersion(definition.promptVersion());
        run.setPromptHash(definition.promptHash());
        run.setModel(definition.model());
        run.setStatus(RunStatus.QUEUED);
        run.setState(AgentState.PLAN);
        run.setStepNo(0);
        run.setRepairCount(0);
        run.setInputJson(write(request.input()));
        List<LlmMessage> initial = new ArrayList<>();
        initial.add(LlmMessage.system(definition.systemPrompt()));
        initial.add(LlmMessage.user(definition.userPrompt()));
        run.setMessagesJson(write(initial));

        run = runRepository.saveAndFlush(run);
        publishStatus(run);
        runWorker.submit(run.getId());
        log.info("created run {} agent={} prompt={} model={}",
                run.getId(), run.getAgentName(), run.getPromptVersion(), run.getModel());
        return viewMapper.toView(run, List.of(), List.of());
    }

    public RunView get(String id) {
        AgentRun run = requireRun(id);
        return viewMapper.toView(
                run,
                stepRepository.findByRunIdOrderByStepNoAsc(id),
                toolCallRepository.findByRunIdOrderByStepNoAscIdAsc(id)
        );
    }

    public AgentRun requireRun(String id) {
        return runRepository.findById(id)
                .orElseThrow(() -> ApiException.notFound("Run not found: " + id));
    }

    public List<RunSummaryView> list() {
        return runRepository.findTop50ByOrderByCreatedAtDesc().stream()
                .map(viewMapper::toSummary)
                .toList();
    }

    public RunView resume(String id) {
        AgentRun run = requireRun(id);
        if (run.getStatus() == RunStatus.SUCCEEDED || run.getStatus() == RunStatus.CANCELLED) {
            throw ApiException.conflict("Run is already finished");
        }
        if (run.getStatus() == RunStatus.FAILED) {
            throw ApiException.conflict("Failed runs cannot be resumed; create a new run");
        }
        if (leaseService.isLeased(id)) {
            throw ApiException.conflict("Run is currently executing");
        }
        run.setStatus(RunStatus.QUEUED);
        run.setLeaseOwner(null);
        run.setLeaseUntil(null);
        run = runRepository.saveAndFlush(run);
        publishStatus(run);
        runWorker.submit(id);
        log.info("resume requested for run {}", id);
        return get(id);
    }

    public RunView cancel(String id) {
        AgentRun run = requireRun(id);
        if (run.isTerminal()) {
            return get(id);
        }
        if (run.getStatus() == RunStatus.QUEUED) {
            run.setStatus(RunStatus.CANCELLED);
            run.setState(AgentState.CANCELLED);
            run.setErrorText("Cancelled by user");
            run = runRepository.saveAndFlush(run);
            publishStatus(run);
            eventBus.complete(id, "done", new DoneEvent(id, run.getStatus().name(), null, run.getErrorText()));
            return get(id);
        }
        redis.opsForValue().set(cancelKey(id), "1", Duration.ofHours(1));
        eventBus.publish(id, "notice", Map.of(
                "message", "Cancel requested. The agent will stop at the next step boundary."));
        log.info("cancel requested for run {}", id);
        return get(id);
    }

    public void crash(String id) {
        AgentRun run = requireRun(id);
        if (run.getStatus() != RunStatus.RUNNING) {
            throw ApiException.conflict("Only running runs can be crashed");
        }
        redis.opsForValue().set(crashKey(id), "1", Duration.ofMinutes(5));
        eventBus.publish(id, "notice", Map.of(
                "message", "Crash scheduled for the next step boundary. Recovery will resume from the last checkpoint."));
        log.info("crash scheduled for run {}", id);
    }

    public DashboardStats stats() {
        Double averageCost = runRepository.averageCost();
        return new DashboardStats(
                runRepository.count(),
                runRepository.countByStatus(RunStatus.SUCCEEDED),
                runRepository.countByStatus(RunStatus.FAILED),
                runRepository.countByStatus(RunStatus.RUNNING),
                runRepository.countByStatus(RunStatus.QUEUED),
                averageCost == null ? 0 : averageCost
        );
    }

    private void publishStatus(AgentRun run) {
        eventBus.publish(run.getId(), "status", new StatusEvent(
                run.getId(), run.getStatus().name(), run.getState().name(), run.getStepNo()));
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot serialize run input", e);
        }
    }

    private String cancelKey(String runId) {
        return "agent:cancel:" + runId;
    }

    private String crashKey(String runId) {
        return "agent:chaos:crash:" + runId;
    }
}
