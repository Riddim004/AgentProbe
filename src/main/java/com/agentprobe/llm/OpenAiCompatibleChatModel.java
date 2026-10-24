package com.agentprobe.llm;

import com.agentprobe.config.LlmProperties;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

public class OpenAiCompatibleChatModel implements ChatModel {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleChatModel.class);

    private final LlmProperties properties;
    private final ObjectMapper mapper;
    private final RestClient client;

    public OpenAiCompatibleChatModel(LlmProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout() == null ? Duration.ofSeconds(10) : properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout() == null ? Duration.ofSeconds(120) : properties.readTimeout());
        this.client = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    @Override
    public LlmResponse chat(LlmRequest request) {
        int maxRetries = Math.max(0, properties.maxRetries());
        for (int attempt = 0; ; attempt++) {
            try {
                return doChat(request);
            } catch (RestClientResponseException e) {
                boolean retryable = e.getStatusCode().value() == 429 || e.getStatusCode().is5xxServerError();
                if (!retryable || attempt >= maxRetries) {
                    throw new LlmException("LLM HTTP " + e.getStatusCode().value() + ": " + trim(e.getResponseBodyAsString()), false, e);
                }
                backoff(attempt, "HTTP " + e.getStatusCode().value());
            } catch (ResourceAccessException e) {
                if (attempt >= maxRetries) {
                    throw new LlmException("LLM connection failed: " + e.getMessage(), true, e);
                }
                backoff(attempt, "connection error");
            }
        }
    }

    private LlmResponse doChat(LlmRequest request) {
        String model = request.model() == null || request.model().isBlank() ? properties.model() : request.model();
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        body.set("messages", mapper.valueToTree(request.messages()));
        if (request.tools() != null && !request.tools().isEmpty()) {
            body.set("tools", mapper.valueToTree(request.tools()));
            body.put("tool_choice", "auto");
        }
        if (request.temperature() != null) {
            body.put("temperature", request.temperature());
        }
        if (request.maxTokens() != null) {
            body.put("max_tokens", request.maxTokens());
        }

        long start = System.nanoTime();
        ChatCompletionResponse response = client.post()
                .uri("/chat/completions")
                .body(body.toString())
                .retrieve()
                .body(ChatCompletionResponse.class);
        long latencyMs = (System.nanoTime() - start) / 1_000_000;

        if (response == null) {
            throw new LlmException("Empty LLM response", true);
        }
        if (response.error() != null) {
            throw new LlmException("LLM error: " + response.error().message(), isRetryable(response.error()), null);
        }
        if (response.choices() == null || response.choices().isEmpty()) {
            throw new LlmException("LLM response has no choices", true);
        }

        ChatCompletionResponse.Choice choice = response.choices().getFirst();
        ChatCompletionResponse.Message message = choice.message();
        ChatCompletionResponse.Usage usage = response.usage();
        LlmResponse.Usage tokenUsage = usage == null
                ? LlmResponse.Usage.empty()
                : new LlmResponse.Usage(usage.promptTokens(), usage.completionTokens(), usage.totalTokens());

        List<ToolCall> toolCalls = message == null || message.toolCalls() == null ? List.of() : message.toolCalls();
        LlmResponse result = new LlmResponse(
                response.model() == null ? model : response.model(),
                message == null ? null : message.content(),
                message == null ? null : message.reasoningContent(),
                toolCalls,
                choice.finishReason(),
                tokenUsage,
                latencyMs
        );
        log.info("llm model={} finish={} toolCalls={} promptTokens={} completionTokens={} latencyMs={}",
                result.model(), result.finishReason(), toolCalls.size(),
                tokenUsage.promptTokens(), tokenUsage.completionTokens(), latencyMs);
        return result;
    }

    private boolean isRetryable(ChatCompletionResponse.Error error) {
        return error.code() != null && (error.code().contains("429") || error.code().startsWith("5"));
    }

    private void backoff(int attempt, String reason) {
        long sleepMs = Math.min(4000, 500L * (1L << Math.min(attempt, 3)));
        log.warn("llm retry attempt={} reason={} sleepMs={}", attempt + 1, reason, sleepMs);
        try {
            Thread.sleep(sleepMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("Interrupted while retrying LLM call", false, e);
        }
    }

    private String trim(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ChatCompletionResponse(
            String id,
            String model,
            List<Choice> choices,
            Usage usage,
            Error error
    ) {
        @JsonIgnoreProperties(ignoreUnknown = true)
        record Choice(
                int index,
                Message message,
                @JsonProperty("finish_reason") String finishReason
        ) {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Message(
                String role,
                String content,
                @JsonProperty("reasoning_content") String reasoningContent,
                @JsonProperty("tool_calls") List<ToolCall> toolCalls
        ) {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Usage(
                @JsonProperty("prompt_tokens") int promptTokens,
                @JsonProperty("completion_tokens") int completionTokens,
                @JsonProperty("total_tokens") int totalTokens
        ) {
        }

        record Error(String message, String code) {
        }
    }
}
