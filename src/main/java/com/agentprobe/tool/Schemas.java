package com.agentprobe.tool;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

public final class Schemas {

    private Schemas() {
    }

    public static ObjectNode object() {
        ObjectNode schema = JsonNodeFactory.instance.objectNode();
        schema.put("type", "object");
        schema.set("properties", JsonNodeFactory.instance.objectNode());
        schema.put("additionalProperties", false);
        return schema;
    }

    public static ObjectNode string(ObjectNode schema, String name, String description) {
        ObjectNode property = properties(schema).putObject(name);
        property.put("type", "string");
        property.put("description", description);
        return schema;
    }

    public static ObjectNode integer(ObjectNode schema, String name, String description) {
        ObjectNode property = properties(schema).putObject(name);
        property.put("type", "integer");
        property.put("description", description);
        return schema;
    }

    public static ObjectNode arrayOfStrings(ObjectNode schema, String name, String description) {
        ObjectNode property = properties(schema).putObject(name);
        property.put("type", "array");
        property.put("description", description);
        ObjectNode items = property.putObject("items");
        items.put("type", "string");
        return schema;
    }

    public static ObjectNode required(ObjectNode schema, String... names) {
        ArrayNode required = schema.putArray("required");
        for (String name : names) {
            required.add(name);
        }
        return schema;
    }

    private static ObjectNode properties(ObjectNode schema) {
        return (ObjectNode) schema.get("properties");
    }
}
