package com.agentprobe.tools.sql;

import com.agentprobe.tool.AgentTool;
import com.agentprobe.tool.Schemas;
import com.agentprobe.tool.ToolContext;
import com.agentprobe.tool.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class ValidateIndexTool implements AgentTool {

    private final SandboxService sandboxService;
    private final ObjectMapper mapper;
    private final JsonNode schema;

    public ValidateIndexTool(SandboxService sandboxService, ObjectMapper mapper) {
        this.sandboxService = sandboxService;
        this.mapper = mapper;
        this.schema = Schemas.required(
                Schemas.string(Schemas.object(), "sql", "The original slow SELECT query"),
                "sql"
        );
        Schemas.arrayOfStrings((ObjectNode) schema, "ddl",
                "Candidate index DDLs, for example CREATE INDEX idx_orders_user ON orders(user_id)");
        Schemas.required((ObjectNode) schema, "ddl");
    }

    @Override
    public String name() {
        return "validate_index";
    }

    @Override
    public String description() {
        return "Validate candidate indexes in a disposable sandbox. It clones the referenced tables, measures the query before and after creating the indexes, and returns the measured speedup. Always call this before recommending an index; never claim an unmeasured speedup.";
    }

    @Override
    public JsonNode parameterSchema() {
        return schema;
    }

    @Override
    public boolean sideEffecting() {
        return true;
    }

    @Override
    public int timeoutSeconds() {
        return 180;
    }

    @Override
    public ToolResult execute(ToolContext context, JsonNode arguments) {
        String sql = arguments.path("sql").asText(null);
        if (sql == null || sql.isBlank()) {
            return ToolResult.error("sql is required");
        }
        JsonNode ddlNode = arguments.path("ddl");
        if (!ddlNode.isArray() || ddlNode.isEmpty()) {
            return ToolResult.error("ddl must be a non-empty array of index DDL statements");
        }
        List<String> ddls = new ArrayList<>();
        ddlNode.forEach(node -> ddls.add(node.asText()));
        try {
            SandboxService.SandboxValidation validation =
                    sandboxService.validateIndexes(context.runId(), context.stepNo(), sql, ddls);
            ObjectNode data = mapper.createObjectNode();
            data.put("speedup", validation.speedup());
            data.put("beforeMs", validation.beforeMs());
            data.put("afterMs", validation.afterMs());
            data.put("verdict", validation.speedup() >= 1.5 ? "faster" : "no_significant_improvement");
            data.set("appliedDdl", mapper.valueToTree(validation.appliedDdl()));
            data.set("tables", mapper.valueToTree(validation.tables()));
            data.put("rowsCopied", validation.rowsCopied());
            data.put("planBefore", truncate(validation.planBefore(), 2500));
            data.put("planAfter", truncate(validation.planAfter(), 2500));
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
