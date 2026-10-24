package com.agentprobe.tools.sql;

import com.agentprobe.tool.AgentTool;
import com.agentprobe.tool.Schemas;
import com.agentprobe.tool.ToolContext;
import com.agentprobe.tool.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

@Component
public class ListTablesTool implements AgentTool {

    private final SchemaCatalog schemaCatalog;
    private final ObjectMapper mapper;
    private final JsonNode schema;

    public ListTablesTool(SchemaCatalog schemaCatalog, ObjectMapper mapper) {
        this.schemaCatalog = schemaCatalog;
        this.mapper = mapper;
        this.schema = Schemas.object();
    }

    @Override
    public String name() {
        return "list_tables";
    }

    @Override
    public String description() {
        return "List tables in the shop database with estimated row counts and index sizes. Start here to discover the schema.";
    }

    @Override
    public JsonNode parameterSchema() {
        return schema;
    }

    @Override
    public ToolResult execute(ToolContext context, JsonNode arguments) {
        return ToolResult.ok(mapper.valueToTree(schemaCatalog.tables()));
    }
}
