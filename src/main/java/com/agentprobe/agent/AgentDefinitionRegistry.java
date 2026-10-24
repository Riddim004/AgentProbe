package com.agentprobe.agent;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class AgentDefinitionRegistry {

    private final Map<String, AgentDefinitionProvider> providers;

    public AgentDefinitionRegistry(List<AgentDefinitionProvider> providerList) {
        Map<String, AgentDefinitionProvider> registered = new LinkedHashMap<>();
        for (AgentDefinitionProvider provider : providerList) {
            AgentDefinitionProvider previous = registered.put(provider.agentName(), provider);
            if (previous != null) {
                throw new IllegalStateException("Duplicate agent name: " + provider.agentName());
            }
        }
        this.providers = Map.copyOf(registered);
    }

    public AgentDefinitionProvider get(String agentName) {
        AgentDefinitionProvider provider = providers.get(agentName);
        if (provider == null) {
            throw new IllegalArgumentException("Unknown agent: " + agentName);
        }
        return provider;
    }
}
