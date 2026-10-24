package com.agentprobe.config;

import com.agentprobe.llm.ChatModel;
import com.agentprobe.llm.OpenAiCompatibleChatModel;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class LlmConfig {

    @Bean
    @ConditionalOnMissingBean(ChatModel.class)
    public ChatModel chatModel(LlmProperties properties, ObjectMapper objectMapper) {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new IllegalStateException("ZHIPU_API_KEY is missing. Put it in .env or export it as an environment variable.");
        }
        return new OpenAiCompatibleChatModel(properties, objectMapper);
    }
}
