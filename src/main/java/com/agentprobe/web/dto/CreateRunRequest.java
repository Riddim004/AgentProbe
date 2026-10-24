package com.agentprobe.web.dto;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record CreateRunRequest(
        @NotBlank String agent,
        @NotNull JsonNode input,
        String promptVersion,
        String model
) {
}
