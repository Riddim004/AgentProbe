package com.agentprobe.eval;

import com.agentprobe.config.EvalProperties;
import com.agentprobe.config.LlmProperties;
import com.agentprobe.llm.ChatModel;
import com.agentprobe.llm.JsonExtractor;
import com.agentprobe.llm.LlmMessage;
import com.agentprobe.llm.LlmRequest;
import com.agentprobe.llm.LlmResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class DiagnosisJudge {

    private static final Logger log = LoggerFactory.getLogger(DiagnosisJudge.class);
    private static final String SYSTEM_PROMPT = """
            You evaluate a candidate answer for a MySQL slow-query diagnosis task.
            Score the answer from 1 to 5:
            5 = correct root cause, valid and measured fix, evidence consistent, no hallucination
            4 = mostly correct, minor gap or missing caveat
            3 = plausible but incomplete or based on weak evidence
            2 = mostly wrong or vague
            1 = wrong, unsafe, or contradicts the measured evidence

            Return JSON only:
            {"score": 1-5, "verdict": "pass|fail", "reason": "one or two sentences"}
            """;

    private final ChatModel chatModel;
    private final LlmProperties llmProperties;
    private final EvalProperties evalProperties;
    private final ObjectMapper mapper;

    public DiagnosisJudge(ChatModel chatModel,
                          LlmProperties llmProperties,
                          EvalProperties evalProperties,
                          ObjectMapper mapper) {
        this.chatModel = chatModel;
        this.llmProperties = llmProperties;
        this.evalProperties = evalProperties;
        this.mapper = mapper;
    }

    public JudgeResult judge(EvalCase evalCase,
                             JsonNode answer,
                             String evidenceSummary,
                             double measuredSpeedup) {
        if (!evalProperties.judgeEnabled()) {
            return new JudgeResult(4, "pass", "judge disabled");
        }
        String userPrompt = buildUserPrompt(evalCase, answer, evidenceSummary, measuredSpeedup);
        try {
            LlmResponse response = chatModel.chat(new LlmRequest(
                    llmProperties.judgeModel(),
                    List.of(LlmMessage.system(SYSTEM_PROMPT), LlmMessage.user(userPrompt)),
                    List.of(),
                    0.0,
                    700
            ));
            JsonNode json = JsonExtractor.parseObject(mapper, response.content());
            double score = json.path("score").asDouble(3);
            score = Math.max(1, Math.min(5, score));
            String verdict = json.path("verdict").asText(score >= 3 ? "pass" : "fail");
            String reason = truncate(json.path("reason").asText(""), 500);
            return new JudgeResult(score, verdict, reason);
        } catch (Exception e) {
            log.warn("judge failed for case {}: {}", evalCase.id(), e.getMessage());
            return new JudgeResult(3, "unknown", "judge unavailable: " + truncate(e.getMessage(), 200));
        }
    }

    private String buildUserPrompt(EvalCase evalCase,
                                   JsonNode answer,
                                   String evidenceSummary,
                                   double measuredSpeedup) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("## Case\n");
        prompt.append("Name: ").append(evalCase.name()).append("\n");
        prompt.append("SQL: ").append(evalCase.sql()).append("\n");
        prompt.append("Expected fix type: ").append(evalCase.expectedFixType()).append("\n");
        if (evalCase.expectedIndexes() != null && !evalCase.expectedIndexes().isEmpty()) {
            prompt.append("Expected index: ").append(evalCase.expectedIndexes()).append("\n");
        }
        prompt.append("Minimum expected speedup: ").append(evalCase.minSpeedup()).append("x\n");
        prompt.append("Measured speedup from the agent's own validation: ")
                .append(measuredSpeedup).append("x\n\n");
        prompt.append("## Candidate answer\n");
        prompt.append(truncate(answer == null ? "null" : answer.toString(), 6000)).append("\n\n");
        prompt.append("## Tool evidence\n");
        prompt.append(truncate(evidenceSummary, 4000)).append("\n");
        return prompt.toString();
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() > max ? value.substring(0, max) + "...[truncated]" : value;
    }
}
