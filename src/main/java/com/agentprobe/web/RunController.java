package com.agentprobe.web;

import com.agentprobe.agent.RunEventBus;
import com.agentprobe.agent.RunService;
import com.agentprobe.web.dto.CreateRunRequest;
import com.agentprobe.web.dto.DoneEvent;
import com.agentprobe.web.dto.RunSummaryView;
import com.agentprobe.web.dto.RunView;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/runs")
public class RunController {

    private final RunService runService;
    private final RunEventBus eventBus;

    public RunController(RunService runService, RunEventBus eventBus) {
        this.runService = runService;
        this.eventBus = eventBus;
    }

    @PostMapping
    public ResponseEntity<RunView> create(@Valid @RequestBody CreateRunRequest request) {
        RunView view = runService.create(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @GetMapping
    public List<RunSummaryView> list() {
        return runService.list();
    }

    @GetMapping("/{id}")
    public RunView get(@PathVariable String id) {
        return runService.get(id);
    }

    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable String id) {
        RunView run = runService.get(id);
        SseEmitter emitter = eventBus.subscribe(id);
        try {
            emitter.send(SseEmitter.event().name("snapshot").data(run, MediaType.APPLICATION_JSON));
            if (isTerminal(run.status())) {
                eventBus.complete(id, "done", new DoneEvent(id, run.status(), run.result(), run.error()));
            }
        } catch (IOException e) {
            emitter.completeWithError(e);
        }
        return emitter;
    }

    @PostMapping("/{id}/resume")
    public RunView resume(@PathVariable String id) {
        return runService.resume(id);
    }

    @PostMapping("/{id}/cancel")
    public RunView cancel(@PathVariable String id) {
        return runService.cancel(id);
    }

    @PostMapping("/{id}/crash")
    public ResponseEntity<Map<String, Object>> crash(@PathVariable String id) {
        runService.crash(id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "runId", id,
                "message", "Crash scheduled for the next step boundary"));
    }

    private boolean isTerminal(String status) {
        return "SUCCEEDED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
    }
}
