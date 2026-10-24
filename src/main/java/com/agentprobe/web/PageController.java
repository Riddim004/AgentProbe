package com.agentprobe.web;

import com.agentprobe.agent.RunService;
import com.agentprobe.eval.EvalService;
import com.agentprobe.web.dto.EvalSummaryView;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.List;

@Controller
public class PageController {

    private final RunService runService;
    private final EvalService evalService;

    public PageController(RunService runService, EvalService evalService) {
        this.runService = runService;
        this.evalService = evalService;
    }

    @GetMapping("/")
    public String dashboard(Model model) {
        model.addAttribute("runs", runService.list());
        model.addAttribute("stats", runService.stats());
        model.addAttribute("evals", evalService.list().stream().limit(10).toList());
        return "dashboard";
    }

    @GetMapping("/runs/{id}")
    public String run(@PathVariable String id, Model model) {
        model.addAttribute("run", runService.get(id));
        return "run";
    }

    @GetMapping("/evals")
    public String evals(Model model) {
        model.addAttribute("evals", evalService.list());
        model.addAttribute("baselines", baselineOptions());
        return "evals";
    }

    @GetMapping("/evals/{id}")
    public String eval(@PathVariable String id, Model model) {
        model.addAttribute("eval", evalService.get(id));
        model.addAttribute("baselines", baselineOptions());
        return "eval";
    }

    private List<EvalSummaryView> baselineOptions() {
        return evalService.list().stream()
                .filter(e -> "SUCCEEDED".equals(e.status()) || "FAILED".equals(e.status()))
                .toList();
    }
}
