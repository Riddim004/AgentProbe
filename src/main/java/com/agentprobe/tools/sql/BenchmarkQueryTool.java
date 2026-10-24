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
public class BenchmarkQueryTool implements AgentTool {

    private final ReadOnlySqlExecutor sqlExecutor;
    private final ObjectMapper mapper;
    private final JsonNode schema;

    public BenchmarkQueryTool(ReadOnlySqlExecutor sqlExecutor, ObjectMapper mapper) {
        this.sqlExecutor = sqlExecutor;
        this.mapper = mapper;
        this.schema = Schemas.required(
                Schemas.string(Schemas.object(), "sql", "A single read-only SELECT statement"),
                "sql"
        );
        Schemas.string((ObjectNode) schema, "label", "Optional label such as original or rewritten");
    }

    @Override
    public String name() {
        return "benchmark_query";
    }

    @Override
    public String description() {
        return "Measure the median latency of a SELECT query over three runs. Use it to compare a rewritten SQL against the original, or to quantify how slow the original query is.";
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
            ReadOnlySqlExecutor.QueryMeasurement measurement = sqlExecutor.measure(sql);
            ObjectNode data = mapper.createObjectNode();
            data.put("label", arguments.path("label").asText("query"));
            data.put("medianMs", measurement.medianMs());
            data.put("p95Ms", measurement.p95Ms());
            data.put("rows", measurement.rows());
            data.put("runs", measurement.runs());
            return ToolResult.ok(data);
        } catch (Exception e) {
            return ToolResult.error(e.getMessage());
        }
    }
}
