package com.agentprobe.llm;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class JsonExtractor {

    private JsonExtractor() {
    }

    public static JsonNode parseObject(ObjectMapper mapper, String text) {
        String json = extractObject(text);
        try {
            JsonNode node = mapper.readTree(json);
            if (node == null || !node.isObject()) {
                throw new JsonExtractionException("Expected a JSON object, got: " + snippet(text));
            }
            return node;
        } catch (JsonProcessingException e) {
            throw new JsonExtractionException("Invalid JSON: " + e.getOriginalMessage() + " | text=" + snippet(text), e);
        }
    }

    public static String extractObject(String text) {
        if (text == null) {
            return "";
        }
        String value = text.trim();
        int fence = value.indexOf("```");
        if (fence >= 0) {
            int start = value.indexOf('\n', fence);
            int end = value.indexOf("```", start < 0 ? fence + 3 : start + 1);
            if (start >= 0 && end > start) {
                value = value.substring(start + 1, end).trim();
            }
        }
        int first = value.indexOf('{');
        if (first < 0) {
            return value;
        }
        boolean inString = false;
        boolean escaped = false;
        int depth = 0;
        for (int i = first; i < value.length(); i++) {
            char c = value.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return value.substring(first, i + 1);
                }
            }
        }
        return value.substring(first);
    }

    private static String snippet(String text) {
        if (text == null) {
            return "null";
        }
        String value = text.replaceAll("\\s+", " ").trim();
        return value.length() > 300 ? value.substring(0, 300) + "..." : value;
    }

    public static class JsonExtractionException extends RuntimeException {
        public JsonExtractionException(String message) {
            super(message);
        }

        public JsonExtractionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
