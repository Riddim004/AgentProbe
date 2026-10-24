package com.agentprobe.eval;

import java.util.List;

public record EvalDataset(String version, List<EvalCase> cases) {
}
