package com.agentprobe.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

@Component
public class RunWorker {

    private static final Logger log = LoggerFactory.getLogger(RunWorker.class);

    private final ThreadPoolTaskExecutor executor;
    private final AgentRuntime runtime;

    public RunWorker(@Qualifier("runExecutor") ThreadPoolTaskExecutor executor, AgentRuntime runtime) {
        this.executor = executor;
        this.runtime = runtime;
    }

    public void submit(String runId) {
        try {
            executor.execute(() -> runtime.execute(runId));
        } catch (TaskRejectedException e) {
            log.warn("run {} was rejected by the executor; it will be retried by the recovery scheduler", runId);
        }
    }
}
