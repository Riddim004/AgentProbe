package com.agentprobe.web.dto;

import java.math.BigDecimal;

public record RunSummaryView(
        String id,
        String status,
        String state,
        String model,
        String promptVersion,
        int stepNo,
        String inputPreview,
        BigDecimal estimatedCost,
        String createdAt,
        long durationMs
) {
}
