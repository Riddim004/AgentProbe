package com.agentprobe.tool;

import com.agentprobe.llm.ToolSpec;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class ToolRegistry {

    private final Map<String, AgentTool> tools;

    public ToolRegistry(List<AgentTool> toolList) {
        Map<String, AgentTool> registered = new LinkedHashMap<>();
        for (AgentTool tool : toolList) {
            AgentTool previous = registered.put(tool.name(), tool);
            if (previous != null) {
                throw new IllegalStateException("Duplicate tool name: " + tool.name());
            }
        }
        this.tools = Map.copyOf(registered);
    }

    public AgentTool get(String name) {
        AgentTool tool = tools.get(name);
        if (tool == null) {
            throw new IllegalArgumentException("Unknown tool: " + name);
        }
        return tool;
    }

    public boolean contains(String name) {
        return tools.containsKey(name);
    }

    public List<AgentTool> list() {
        return tools.values().stream()
                .sorted(Comparator.comparing(AgentTool::name))
                .toList();
    }

    public List<ToolSpec> specs(List<String> names) {
        if (names == null || names.isEmpty()) {
            return list().stream().map(this::toSpec).toList();
        }
        return names.stream()
                .map(this::get)
                .map(this::toSpec)
                .toList();
    }

    private ToolSpec toSpec(AgentTool tool) {
        return ToolSpec.of(tool.name(), tool.description(), tool.parameterSchema());
    }
}
