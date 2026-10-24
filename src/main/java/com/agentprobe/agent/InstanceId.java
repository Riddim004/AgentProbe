package com.agentprobe.agent;

import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.util.UUID;

@Component
public class InstanceId {

    private final String value;

    public InstanceId() {
        String host = "unknown";
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception ignored) {
            // hostname is best-effort only
        }
        String pid = ManagementFactory.getRuntimeMXBean().getName().split("@")[0];
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String candidate = host + ":" + pid + ":" + suffix;
        this.value = candidate.length() > 96 ? candidate.substring(0, 96) : candidate;
    }

    public String value() {
        return value;
    }
}
