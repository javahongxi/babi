package org.hongxi.babi.spring.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

@ConfigurationProperties(DashScopeProperties.PREFIX)
public record DashScopeProperties(
        String apiKey,
        @NestedConfigurationProperty
        ChatProperties chat,
        @NestedConfigurationProperty
        ImageProperties image,
        @NestedConfigurationProperty
        SpeechProperties speech
) {
    static final String PREFIX = "babi.dashscope";
}
