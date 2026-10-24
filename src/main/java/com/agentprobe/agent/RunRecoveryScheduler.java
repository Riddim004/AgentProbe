package com.agentprobe.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;

@Component
public class RunRecoveryScheduler {

    private static final Logger log = LoggerFactory.getLogger(RunRecoveryScheduler.class);

    private final AgentRunRepository runRepository;
    private final RunWorker runWorker;
    private final RunEventBus eventBus;

    public RunRecoveryScheduler(AgentRunRepository runRepository, RunWorker runWorker, RunEventBus eventBus) {
        this.runRepository = runRepository;
        this.runWorker = runWorker;
        this.eventBus = eventBus;
    }

    @Scheduled(fixedDelayString = "${agentprobe.runtime.recovery-interval-ms:5000}")
    public void recover() {
        Instant now = Instant.now();
        for (AgentRun run : runRepository.findStale(RunStatus.RUNNING, now, PageRequest.of(0, 10))) {
            log.info("recovering stale run {} from step {}", run.getId(), run.getStepNo());
            eventBus.publish(run.getId(), "notice", Map.of(
                    "message", "Recovered a stale run at step " + run.getStepNo()
                            + ". Resuming from the last checkpoint."));
            runWorker.submit(run.getId());
        }
        for (AgentRun run : runRepository.findTop10ByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(
                RunStatus.QUEUED, now.minusSeconds(5))) {
            runWorker.submit(run.getId());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        recover();
    }
}
