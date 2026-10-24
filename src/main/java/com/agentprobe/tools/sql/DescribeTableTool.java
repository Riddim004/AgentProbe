package com.agentprobe.tools.sql;

import com.agentprobe.tool.AgentTool;
import com.agentprobe.tool.Schemas;
import com.agentprobe.tool.ToolContext;
import com.agentprobe.tool.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

@Component
public class DescribeTableTool implements AgentTool {

    private final SchemaCatalog schemaCatalog;
    private final ObjectMapper mapper;
    private final JsonNode schema;

    public DescribeTableTool(SchemaCatalog schemaCatalog, ObjectMapper mapper) {
        this.schemaCatalog = schemaCatalog;
        this.mapper = mapper;
        this.schema = Schemas.required(
                Schemas.string(Schemas.object(), "table", "Table name, for example orders"),
                "table"
        );
    }

    @Override
    public String name() {
        return "describe_table";
    }

    @Override
    public String description() {
        return "Describe a table: columns and types, existing indexes, primary key, and the CREATE TABLE statement. Call this before proposing an index.";
    }

    @Override
    public JsonNode parameterSchema() {
        return schema;
    }

    @Override
    public ToolResult execute(ToolContext context, JsonNode arguments) {
        String table = arguments.path("table").asText(null);
        if (table == null || table.isBlank()) {
            return ToolResult.error("table is required");
        }
        try {
            return ToolResult.ok(mapper.valueToTree(schemaCatalog.describe(table)));
        } catch (Exception e) {
            return ToolResult.error(e.getMessage());
        }
    }
}
