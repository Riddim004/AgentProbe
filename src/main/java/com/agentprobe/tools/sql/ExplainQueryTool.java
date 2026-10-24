package com.agentprobe.tools.sql;

import com.agentprobe.tool.AgentTool;
import com.agentprobe.tool.Schemas;
import com.agentprobe.tool.ToolContext;
import com.agentprobe.tool.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

@Component
public class ExplainQueryTool implements AgentTool {

    private final ReadOnlySqlExecutor sqlExecutor;
    private final ObjectMapper mapper;
    private final JsonNode schema;

    public ExplainQueryTool(ReadOnlySqlExecutor sqlExecutor, ObjectMapper mapper) {
        this.sqlExecutor = sqlExecutor;
        this.mapper = mapper;
        this.schema = Schemas.required(
                Schemas.string(Schemas.object(), "sql", "A single read-only SELECT statement"),
                "sql"
        );
    }

    @Override
    public String name() {
        return "explain_query";
    }

    @Override
    public String description() {
        return "Run EXPLAIN FORMAT=JSON and EXPLAIN ANALYZE on a SELECT. Use it to confirm which table is scanned, whether an index is used, and how many rows are examined.";
    }

    @Override
    public JsonNode parameterSchema() {
        return schema;
    }

    @Override
    public ToolResult execute(ToolContext context, JsonNode arguments) {
        String sql = arguments.path("sql").asText(null);
        if (sql == null || sql.isBlank()) {
            return ToolResult.error("sql is required");
        }
        try {
            ReadOnlySqlExecutor.ExplainResult result = sqlExecutor.explain(sql);
            ObjectNode data = mapper.createObjectNode();
            try {
                data.set("plan", mapper.readTree(result.planJson()));
            } catch (Exception e) {
                data.put("plan", result.planJson());
            }
            data.put("summary", result.summary());
            data.put("analyze", truncate(result.analyzeText(), 4000));
            return ToolResult.ok(data);
        } catch (Exception e) {
            return ToolResult.error(e.getMessage());
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) + "...[truncated]" : value;
    }
}
