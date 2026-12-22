package org.hongxi.babi.spring.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for cross-session long-term memory.
 *
 * @param enabled           whether the memory tools are registered and MEMORY.md is injected
 * @param dir               root directory of the memory store (one subdirectory per session)
 * @param maxInjectionChars maximum characters of MEMORY.md injected into the system prompt
 * @param searchLimit       default number of entries returned by memory_search
 */
@ConfigurationProperties(MemoryProperties.PREFIX)
public record MemoryProperties(
        Boolean enabled,
        String dir,
        Integer maxInjectionChars,
        Integer searchLimit
) {
    static final String PREFIX = "babi.agent.memory";

    public MemoryProperties {
        if (enabled == null) enabled = true;
        if (dir == null || dir.isBlank()) dir = "~/.babi/memory";
        if (maxInjectionChars == null || maxInjectionChars <= 0) maxInjectionChars = 4000;
        if (searchLimit == null || searchLimit <= 0) searchLimit = 10;
    }
}
