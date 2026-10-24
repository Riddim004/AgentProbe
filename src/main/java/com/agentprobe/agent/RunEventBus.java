package com.agentprobe.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
public class RunEventBus {

    private static final Logger log = LoggerFactory.getLogger(RunEventBus.class);

    private final Map<String, CopyOnWriteArrayList<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public SseEmitter subscribe(String runId) {
        SseEmitter emitter = new SseEmitter(0L);
        emitters.computeIfAbsent(runId, key -> new CopyOnWriteArrayList<>()).add(emitter);
        emitter.onCompletion(() -> remove(runId, emitter));
        emitter.onTimeout(() -> remove(runId, emitter));
        emitter.onError(error -> remove(runId, emitter));
        return emitter;
    }

    public void publish(String runId, String event, Object payload) {
        List<SseEmitter> listeners = emitters.get(runId);
        if (listeners == null || listeners.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : listeners) {
            try {
                emitter.send(SseEmitter.event().name(event).data(payload, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                remove(runId, emitter);
            }
        }
    }

    public void complete(String runId, String event, Object payload) {
        List<SseEmitter> listeners = emitters.remove(runId);
        if (listeners == null) {
            return;
        }
        for (SseEmitter emitter : listeners) {
            try {
                emitter.send(SseEmitter.event().name(event).data(payload, MediaType.APPLICATION_JSON));
                emitter.complete();
            } catch (IOException | IllegalStateException e) {
                emitter.completeWithError(e);
            }
        }
    }

    @Scheduled(fixedRate = 15_000)
    public void heartbeat() {
        emitters.forEach((runId, listeners) -> {
            for (SseEmitter emitter : listeners) {
                try {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                } catch (IOException | IllegalStateException e) {
                    remove(runId, emitter);
                }
            }
        });
    }

    private void remove(String runId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> listeners = emitters.get(runId);
        if (listeners != null) {
            listeners.remove(emitter);
            if (listeners.isEmpty()) {
                emitters.remove(runId);
            }
        }
        log.debug("sse listener removed runId={} remaining={}", runId,
                listeners == null ? 0 : listeners.size());
    }
}
