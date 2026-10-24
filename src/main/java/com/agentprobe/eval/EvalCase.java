package com.agentprobe.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record EvalCase(
        String id,
        String name,
        String sql,
        int observedLatencyMs,
        String expectedFixType,
        List<ExpectedIndex> expectedIndexes,
        double minSpeedup,
        double weight,
        String notes
) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExpectedIndex(String table, List<String> columns) {
    }

    public double weightOrDefault() {
        return weight <= 0 ? 1.0 : weight;
    }
}
