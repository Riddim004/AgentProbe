package com.agentprobe.agent;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CheckpointService {

    private final AgentRunRepository runRepository;
    private final AgentStepRepository stepRepository;

    public CheckpointService(AgentRunRepository runRepository, AgentStepRepository stepRepository) {
        this.runRepository = runRepository;
        this.stepRepository = stepRepository;
    }

    @Transactional
    public AgentRun save(AgentRun run, AgentStep step) {
        if (step != null) {
            stepRepository.save(step);
        }
        return runRepository.save(run);
    }

    @Transactional
    public AgentRun save(AgentRun run) {
        return runRepository.save(run);
    }
}
