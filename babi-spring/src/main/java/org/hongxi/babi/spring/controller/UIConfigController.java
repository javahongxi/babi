package org.hongxi.babi.spring.controller;

import org.hongxi.babi.spring.config.DashScopeProperties;
import org.hongxi.babi.spring.model.ModelCatalog;
import org.hongxi.babi.spring.service.SpeechService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * UI configuration endpoint for frontend display settings.
 */
@RestController
@RequestMapping("/api/ui")
public class UIConfigController {

    private final DashScopeProperties properties;
    private final SpeechService speechService;

    public UIConfigController(DashScopeProperties properties, SpeechService speechService) {
        this.properties = properties;
        this.speechService = speechService;
    }

    @GetMapping("/config")
    public Mono<Map<String, Object>> config() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("badge", "Spring AI");
        config.put("models", ModelCatalog.list());
        config.put("defaultModel", properties.chat().model());
        config.put("speech", Map.of("enabled", speechService.isEnabled()));
        return Mono.just(config);
    }
}
