package com.agentprobe.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonExtractorTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void extractsObjectFromMarkdownFence() {
        String text = """
                Here is the answer:
                ```json
                {"type":"INDEX","ddl":["CREATE INDEX idx ON orders(user_id)"]}
                ```
                """;

        JsonNode node = JsonExtractor.parseObject(mapper, text);

        assertThat(node.path("type").asText()).isEqualTo("INDEX");
    }

    @Test
    void extractsBalancedObjectSurroundedByProse() {
        String text = "Result: {\"score\": 5, \"verdict\": \"pass\", \"reason\": \"braces {inside} strings\"} done";

        JsonNode node = JsonExtractor.parseObject(mapper, text);

        assertThat(node.path("score").asInt()).isEqualTo(5);
    }

    @Test
    void rejectsNonObjectJson() {
        assertThatThrownBy(() -> JsonExtractor.parseObject(mapper, "[1,2,3]"))
                .isInstanceOf(JsonExtractor.JsonExtractionException.class);
    }

    @Test
    void rejectsMalformedJson() {
        assertThatThrownBy(() -> JsonExtractor.parseObject(mapper, "{\"a\": }"))
                .isInstanceOf(JsonExtractor.JsonExtractionException.class)
                .hasMessageContaining("Invalid JSON");
    }
}
