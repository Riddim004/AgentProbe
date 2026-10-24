package com.agentprobe.agent;

import com.fasterxml.jackson.databind.JsonNode;

public interface AgentDefinitionProvider {

    String agentName();

    AgentDefinition definition(String promptVersion, String model, JsonNode input);
}
