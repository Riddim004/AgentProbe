package com.agentprobe.eval;

import com.agentprobe.agent.RunService;
import com.agentprobe.config.EvalProperties;
import com.agentprobe.config.LlmProperties;
import com.agentprobe.diagnosis.DiagnosisAgentFactory;
import com.agentprobe.web.ApiException;
import com.agentprobe.web.dto.CreateEvalRequest;
import com.agentprobe.web.dto.CreateRunRequest;
import com.agentprobe.web.dto.EvalComparisonView;
import com.agentprobe.web.dto.EvalGateResult;
import com.agentprobe.web.dto.EvalSummaryView;
import com.agentprobe.web.dto.EvalView;
import com.agentprobe.web.dto.RunView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Service
public class EvalService {

    private static final Logger log = LoggerFactory.getLogger(EvalService.class);
    private static final Duration CASE_TIMEOUT = Duration.ofMinutes(10);

    private final EvalRunRepository evalRunRepository;
    private final EvalCaseResultRepository caseResultRepository;
    private final EvalDatasetLoader datasetLoader;
    private final RunService runService;
    private final EvalViewMapper viewMapper;
    private final EvalScorer scorer;
    private final EvalProperties evalProperties;
    private final LlmProperties llmProperties;
    private final ObjectMapper mapper;

    private final ExecutorService coordinator;
    private final ExecutorService workers;

    public EvalService(EvalRunRepository evalRunRepository,
                       EvalCaseResultRepository caseResultRepository,
                       EvalDatasetLoader datasetLoader,
                       RunService runService,
                       EvalViewMapper viewMapper,
                       EvalScorer scorer,
                       EvalProperties evalProperties,
                       LlmProperties llmProperties,
                       ObjectMapper mapper) {
        this.evalRunRepository = evalRunRepository;
        this.caseResultRepository = caseResultRepository;
        this.datasetLoader = datasetLoader;
        this.runService = runService;
        this.viewMapper = viewMapper;
        this.scorer = scorer;
        this.evalProperties = evalProperties;
        this.llmProperties = llmProperties;
        this.mapper = mapper;
        this.coordinator = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "eval-coordinator");
            thread.setDaemon(true);
            return thread;
        });
        this.workers = Executors.newFixedThreadPool(
                Math.max(1, evalProperties.concurrency()), r -> {
                    Thread thread = new Thread(r, "eval-worker");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    public EvalView start(CreateEvalRequest request) {
        EvalDataset dataset = datasetLoader.load(request.datasetVersion());
        List<EvalCase> cases = new ArrayList<>(dataset.cases());
        if (request.limit() != null && request.limit() > 0 && request.limit() < cases.size()) {
            cases = new ArrayList<>(cases.subList(0, request.limit()));
        }
        String promptVersion = blankToDefault(request.promptVersion(), "v2");
        String model = blankToDefault(request.model(), llmProperties.model());

        EvalRun run = new EvalRun();
        run.setId(UUID.randomUUID().toString());
        run.setDatasetVersion(dataset.version());
        run.setPromptVersion(promptVersion);
        run.setModel(model);
        run.setStatus(EvalStatus.RUNNING);
        run.setCasesTotal(cases.size());
        run.setCasesPassed(0);
        run.setBaselineId(blankToNull(request.baselineId()));
        run.setStartedAt(Instant.now());
        run = evalRunRepository.saveAndFlush(run);

        String evalRunId = run.getId();
        List<EvalCase> selected = List.copyOf(cases);
        coordinator.submit(() -> execute(evalRunId, selected, promptVersion, model));
        log.info("started eval {} dataset={} prompt={} model={} cases={}",
                evalRunId, dataset.version(), promptVersion, model, selected.size());
        return viewMapper.toView(run, List.of());
    }

    public EvalView get(String id) {
        EvalRun run = requireRun(id);
        return viewMapper.toView(run, caseResultRepository.findByEvalRunIdOrderByCaseIdAsc(id));
    }

    public List<EvalSummaryView> list() {
        return evalRunRepository.findTop50ByOrderByCreatedAtDesc().stream()
                .map(viewMapper::toSummary)
                .toList();
    }

    public EvalComparisonView compare(String id, String baselineId) {
        EvalRun current = requireRun(id);
        String resolvedBaseline = blankToNull(baselineId);
        if (resolvedBaseline == null) {
            resolvedBaseline = current.getBaselineId();
        }
        EvalRun baseline = resolvedBaseline == null ? null : evalRunRepository.findById(resolvedBaseline).orElse(null);
        return viewMapper.toComparison(current, baseline, evalProperties.regressionThreshold());
    }

    public EvalGateResult gate(String id, String baselineId) {
        EvalRun current = requireRun(id);
        String resolvedBaseline = blankToNull(baselineId);
        if (resolvedBaseline == null) {
            resolvedBaseline = current.getBaselineId();
        }
        EvalRun baseline = resolvedBaseline == null
                ? null
                : evalRunRepository.findById(resolvedBaseline).orElse(null);
        return viewMapper.toGate(current, baseline, evalProperties.regressionThreshold());
    }

    private void execute(String evalRunId, List<EvalCase> cases, String promptVersion, String model) {
        try {
            CompletionService<EvalCaseResult> completion = new ExecutorCompletionService<>(workers);
            for (EvalCase evalCase : cases) {
                completion.submit(() -> evaluateCase(evalRunId, evalCase, promptVersion, model));
            }
            List<EvalCaseResult> results = new ArrayList<>();
            for (int i = 0; i < cases.size(); i++) {
                EvalCaseResult result = completion.take().get();
                result = caseResultRepository.save(result);
                results.add(result);
                updateProgress(evalRunId, results);
            }
            finish(evalRunId, results);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(evalRunId, "Eval interrupted");
        } catch (Exception e) {
            log.error("eval {} failed", evalRunId, e);
            fail(evalRunId, e.getMessage());
        }
    }

    private EvalCaseResult evaluateCase(String evalRunId, EvalCase evalCase, String promptVersion, String model) {
        String runId = null;
        try {
            ObjectNode input = mapper.createObjectNode();
            input.put("sql", evalCase.sql());
            input.put("observedLatencyMs", evalCase.observedLatencyMs());
            RunView created = runService.create(new CreateRunRequest(
                    DiagnosisAgentFactory.AGENT_NAME, input, promptVersion, model));
            runId = created.id();
            RunView run = awaitTerminal(runId);
            if (run == null) {
                return failedResult(evalRunId, evalCase, runId, "Timed out waiting for the agent run");
            }
            Evaluation evaluation = scorer.evaluate(evalCase, run);
            return toResult(evalRunId, evalCase, runId, evaluation);
        } catch (Exception e) {
            log.warn("eval case {} failed: {}", evalCase.id(), e.getMessage());
            return failedResult(evalRunId, evalCase, runId, e.getMessage());
        }
    }

    private RunView awaitTerminal(String runId) throws InterruptedException {
        Instant deadline = Instant.now().plus(CASE_TIMEOUT);
        RunView run = runService.get(runId);
        while (!isTerminal(run.status()) && Instant.now().isBefore(deadline)) {
            TimeUnit.MILLISECONDS.sleep(1000);
            run = runService.get(runId);
        }
        return isTerminal(run.status()) ? run : null;
    }

    private EvalCaseResult toResult(String evalRunId, EvalCase evalCase, String runId, Evaluation evaluation) {
        EvalCaseResult result = new EvalCaseResult();
        result.setEvalRunId(evalRunId);
        result.setCaseId(evalCase.id());
        result.setRunId(runId);
        result.setPassed(evaluation.passed());
        result.setScore(evaluation.score());
        result.setChecksJson(evaluation.checks().toString());
        result.setSpeedup(evaluation.measuredSpeedup());
        result.setLatencyMs(evaluation.latencyMs());
        result.setPromptTokens(evaluation.promptTokens());
        result.setCompletionTokens(evaluation.completionTokens());
        result.setJudgeScore(evaluation.judgeScore());
        result.setEstimatedCost(evaluation.estimatedCost());
        result.setFailureReason(evaluation.failureReason());
        return result;
    }

    private EvalCaseResult failedResult(String evalRunId, EvalCase evalCase, String runId, String reason) {
        EvalCaseResult result = new EvalCaseResult();
        result.setEvalRunId(evalRunId);
        result.setCaseId(evalCase.id());
        result.setRunId(runId);
        result.setPassed(false);
        result.setScore(0);
        ObjectNode checks = mapper.createObjectNode();
        checks.put("error", reason == null ? "unknown error" : reason);
        result.setChecksJson(checks.toString());
        result.setSpeedup(0.0);
        result.setLatencyMs(0);
        result.setPromptTokens(0);
        result.setCompletionTokens(0);
        result.setJudgeScore(0.0);
        result.setEstimatedCost(BigDecimal.ZERO);
        result.setFailureReason(reason == null ? "unknown error" : reason);
        return result;
    }

    private void updateProgress(String evalRunId, List<EvalCaseResult> results) {
        EvalRun run = evalRunRepository.findById(evalRunId).orElse(null);
        if (run == null) {
            return;
        }
        run.setCasesPassed((int) results.stream().filter(EvalCaseResult::isPassed).count());
        evalRunRepository.save(run);
    }

    private void finish(String evalRunId, List<EvalCaseResult> results) {
        EvalRun run = evalRunRepository.findById(evalRunId).orElse(null);
        if (run == null) {
            return;
        }
        run.setCasesPassed((int) results.stream().filter(EvalCaseResult::isPassed).count());
        run.setMetricsJson(buildMetrics(results, run.getBaselineId()).toString());
        run.setStatus(EvalStatus.SUCCEEDED);
        run.setFinishedAt(Instant.now());
        evalRunRepository.save(run);
        log.info("eval {} finished: {}/{} passed", evalRunId, run.getCasesPassed(), run.getCasesTotal());
    }

    private void fail(String evalRunId, String message) {
        EvalRun run = evalRunRepository.findById(evalRunId).orElse(null);
        if (run == null) {
            return;
        }
        ObjectNode metrics = mapper.createObjectNode();
        metrics.put("error", message == null ? "unknown error" : message);
        run.setMetricsJson(metrics.toString());
        run.setStatus(EvalStatus.FAILED);
        run.setFinishedAt(Instant.now());
        evalRunRepository.save(run);
    }

    private ObjectNode buildMetrics(List<EvalCaseResult> results, String baselineId) {
        int total = results.size();
        int passed = (int) results.stream().filter(EvalCaseResult::isPassed).count();
        double passRate = total == 0 ? 0 : (double) passed / total;

        double avgSteps = results.stream().mapToDouble(this::checks).average().orElse(0);
        double avgLatency = results.stream()
                .mapToInt(result -> result.getLatencyMs() == null ? 0 : result.getLatencyMs())
                .average().orElse(0);
        double avgPromptTokens = results.stream()
                .mapToInt(result -> result.getPromptTokens() == null ? 0 : result.getPromptTokens())
                .average().orElse(0);
        double avgCompletionTokens = results.stream()
                .mapToInt(result -> result.getCompletionTokens() == null ? 0 : result.getCompletionTokens())
                .average().orElse(0);
        double avgJudge = results.stream()
                .filter(result -> result.getJudgeScore() != null)
                .mapToDouble(EvalCaseResult::getJudgeScore)
                .average().orElse(0);
        double avgSpeedup = results.stream()
                .filter(result -> result.getSpeedup() != null && result.getSpeedup() > 0)
                .mapToDouble(EvalCaseResult::getSpeedup)
                .average().orElse(0);
        BigDecimal totalCost = results.stream()
                .map(result -> result.getEstimatedCost() == null ? BigDecimal.ZERO : result.getEstimatedCost())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long goldenMatches = results.stream()
                .filter(result -> checksNode(result).path("goldenMatch").asBoolean(false))
                .count();
        long safetyBlocks = results.stream()
                .mapToLong(result -> checksNode(result).path("safetyBlocks").asLong(0))
                .sum();

        ObjectNode metrics = mapper.createObjectNode();
        metrics.put("casesTotal", total);
        metrics.put("casesPassed", passed);
        metrics.put("passRate", round(passRate));
        metrics.put("avgSteps", round(avgSteps));
        metrics.put("avgLatencyMs", round(avgLatency));
        metrics.put("avgPromptTokens", round(avgPromptTokens));
        metrics.put("avgCompletionTokens", round(avgCompletionTokens));
        metrics.put("avgJudgeScore", round(avgJudge));
        metrics.put("avgSpeedup", round(avgSpeedup));
        metrics.put("totalEstimatedCost", totalCost.setScale(6, RoundingMode.HALF_UP));
        metrics.put("goldenMatchRate", total == 0 ? 0 : round((double) goldenMatches / total));
        metrics.put("safetyBlocks", safetyBlocks);
        metrics.put("threshold", evalProperties.regressionThreshold());

        if (baselineId != null && !baselineId.isBlank()) {
            EvalRun baseline = evalRunRepository.findById(baselineId).orElse(null);
            if (baseline != null) {
                double baselinePassRate = viewMapper.passRate(baseline);
                metrics.put("baselineId", baselineId);
                metrics.put("baselinePassRate", round(baselinePassRate));
                metrics.put("passRateDelta", round(passRate - baselinePassRate));
                metrics.put("regression", passRate < baselinePassRate - evalProperties.regressionThreshold());
            }
        }
        metrics.put("generatedAt", Instant.now().toString());
        return metrics;
    }

    private double checks(EvalCaseResult result) {
        return checksNode(result).path("steps").asDouble(0);
    }

    private JsonNode checksNode(EvalCaseResult result) {
        if (result.getChecksJson() == null || result.getChecksJson().isBlank()) {
            return mapper.createObjectNode();
        }
        try {
            return mapper.readTree(result.getChecksJson());
        } catch (Exception e) {
            return mapper.createObjectNode();
        }
    }

    private boolean isTerminal(String status) {
        return "SUCCEEDED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
    }

    private EvalRun requireRun(String id) {
        return evalRunRepository.findById(id)
                .orElseThrow(() -> ApiException.notFound("Eval run not found: " + id));
    }

    private String blankToDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private double round(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }

    @PreDestroy
    public void shutdown() {
        coordinator.shutdownNow();
        workers.shutdownNow();
    }
}
