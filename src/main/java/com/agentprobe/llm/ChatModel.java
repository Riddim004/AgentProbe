package com.agentprobe.llm;

public interface ChatModel {

    LlmResponse chat(LlmRequest request);
}
