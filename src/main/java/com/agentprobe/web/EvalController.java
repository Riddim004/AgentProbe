package com.agentprobe.web;

import com.agentprobe.eval.EvalService;
import com.agentprobe.web.dto.CreateEvalRequest;
import com.agentprobe.web.dto.EvalComparisonView;
import com.agentprobe.web.dto.EvalGateResult;
import com.agentprobe.web.dto.EvalSummaryView;
import com.agentprobe.web.dto.EvalView;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/evals")
public class EvalController {

    private final EvalService evalService;

    public EvalController(EvalService evalService) {
        this.evalService = evalService;
    }

    @PostMapping
    public ResponseEntity<EvalView> start(@RequestBody(required = false) CreateEvalRequest request) {
        CreateEvalRequest safe = request == null
                ? new CreateEvalRequest(null, null, null, null, null)
                : request;
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(evalService.start(safe));
    }

    @GetMapping
    public List<EvalSummaryView> list() {
        return evalService.list();
    }

    @GetMapping("/{id}")
    public EvalView get(@PathVariable String id) {
        return evalService.get(id);
    }

    @GetMapping("/{id}/compare")
    public EvalComparisonView compare(@PathVariable String id,
                                      @RequestParam(required = false) String baseline) {
        return evalService.compare(id, baseline);
    }

    @PostMapping("/{id}/gate")
    public ResponseEntity<EvalGateResult> gate(@PathVariable String id,
                                               @RequestParam(required = false) String baseline) {
        EvalGateResult result = evalService.gate(id, baseline);
        return result.passed()
                ? ResponseEntity.ok(result)
                : ResponseEntity.status(HttpStatus.CONFLICT).body(result);
    }
}
