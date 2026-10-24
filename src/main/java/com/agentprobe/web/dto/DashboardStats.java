package com.agentprobe.web.dto;

public record DashboardStats(
        long total,
        long succeeded,
        long failed,
        long running,
        long queued,
        double averageCost
) {
}
