package com.agentprobe.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.Map;

@ConfigurationProperties(prefix = "agentprobe.pricing")
public record PricingProperties(Map<String, ModelPrice> models) {

    public record ModelPrice(BigDecimal inputPer1k, BigDecimal outputPer1k) {
    }

    public BigDecimal estimate(String model, int promptTokens, int completionTokens) {
        ModelPrice price = models == null ? null : models.get(model);
        if (price == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal input = price.inputPer1k()
                .multiply(BigDecimal.valueOf(promptTokens))
                .divide(BigDecimal.valueOf(1000));
        BigDecimal output = price.outputPer1k()
                .multiply(BigDecimal.valueOf(completionTokens))
                .divide(BigDecimal.valueOf(1000));
        return input.add(output);
    }
}
