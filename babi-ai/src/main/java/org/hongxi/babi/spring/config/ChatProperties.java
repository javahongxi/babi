package org.hongxi.babi.spring.config;

public record ChatProperties(
        String model,
        String fallbackModel,
        Double temperature,
        Double topP,
        boolean enableSearch
) {
}
