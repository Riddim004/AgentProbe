package com.agentprobe.tools.sql;

import com.agentprobe.tool.AgentTool;
import com.agentprobe.tool.Schemas;
import com.agentprobe.tool.ToolContext;
import com.agentprobe.tool.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class SampleRowsTool implements AgentTool {

    private final SchemaCatalog schemaCatalog;
    private final ReadOnlySqlExecutor sqlExecutor;
    private final ObjectMapper mapper;
    private final JsonNode schema;

    public SampleRowsTool(SchemaCatalog schemaCatalog, ReadOnlySqlExecutor sqlExecutor, ObjectMapper mapper) {
        this.schemaCatalog = schemaCatalog;
        this.sqlExecutor = sqlExecutor;
        this.mapper = mapper;
        this.schema = Schemas.required(
                Schemas.string(Schemas.object(), "table", "Table name"),
                "table"
        );
        Schemas.integer((ObjectNode) schema, "limit", "Number of rows to sample, 1-20 (default 5)");
    }

    @Override
    public String name() {
        return "sample_rows";
    }

    @Override
    public String description() {
        return "Return up to 20 sample rows from a table. Use it to understand data distribution and column values before choosing an index.";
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
        int limit = arguments.path("limit").asInt(5);
        limit = Math.max(1, Math.min(20, limit));
        try {
            String safeTable = schemaCatalog.requireAllowed(table);
            String sql = "SELECT * FROM `" + safeTable + "` LIMIT " + limit;
            List<Map<String, Object>> rows = sqlExecutor.query(sql);
            ObjectNode data = mapper.createObjectNode();
            data.put("table", safeTable);
            data.put("limit", limit);
            data.set("rows", mapper.valueToTree(rows));
            return ToolResult.ok(data);
        } catch (Exception e) {
            return ToolResult.error(e.getMessage());
        }
    }
}
