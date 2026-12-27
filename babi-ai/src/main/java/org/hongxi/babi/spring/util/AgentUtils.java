package org.hongxi.babi.spring.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Shared constants and utilities for Babi Agent modules.
 */
public final class AgentUtils {

    private static final Logger log = LoggerFactory.getLogger(AgentUtils.class);

    private AgentUtils() {}

    public static final String AGENT_NAME = "BabiAgent";

    /**
     * Resolves a workspace path string, expanding {@code ~} to user.home
     * and converting relative paths to absolute.
     *
     * @param raw the workspace string (maybe {@code ~} or relative)
     * @return resolved absolute path string
     */
    public static String resolveWorkspace(String raw) {
        String expanded = raw.startsWith("~")
                ? System.getProperty("user.home") + raw.substring(1)
                : raw;
        return Path.of(expanded).toAbsolutePath().normalize().toString();
    }

    /**
     * Truncates a string to the given maximum length.
     * Appends a "... (truncated)" marker if the string exceeds {@code maxLen}.
     *
     * @param s      the string to truncate
     * @param maxLen maximum allowed length
     * @return the (possibly truncated) string
     */
    public static String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() > maxLen ? s.substring(0, maxLen) + "\n... (truncated)" : s;
    }

    /**
     * Initialize AGENTS.md in the workspace directory if it doesn't exist.
     * Tries to copy from classpath resource {@code /workspace/AGENTS.md},
     * falls back to creating a minimal default.
     *
     * @param workspacePath the workspace directory
     */
    public static void initAgentsMd(Path workspacePath) {
        Path agentsMd = workspacePath.resolve("AGENTS.md");
        if (Files.exists(agentsMd)) {
            return;
        }
        try {
            // Try loading from classpath resource
            try (InputStream is = AgentUtils.class.getResourceAsStream("/workspace/AGENTS.md")) {
                if (is != null) {
                    Files.copy(is, agentsMd, StandardCopyOption.REPLACE_EXISTING);
                    log.info("Initialized AGENTS.md from classpath resource");
                    return;
                }
            }
            // Fallback: create a minimal AGENTS.md
            String defaultContent = """
                    # BabiAgent
                    
                    You are BabiAgent, a local-first AI office assistant with expert coding skills.
                    
                    ## Rules
                    
                    - When the user provides a URL, ALWAYS call fetch_url FIRST
                    - For GitHub URLs, use github_api_request (NOT fetch_url)
                    - NEVER fabricate content from resources you have not accessed
                    - Be cautious with destructive commands
                    - IMAGE OUTPUT: Wrap image URLs in Markdown syntax for inline rendering
                    """;
            Files.writeString(agentsMd, defaultContent);
            log.info("Created default AGENTS.md in workspace");
        } catch (IOException e) {
            log.warn("Failed to initialize AGENTS.md: {}", e.getMessage());
        }
    }

    /** Seed subagent declaration filenames (resources under /workspace/subagents/). */
    private static final String[] SUBAGENT_SPECS = {
            "code-reviewer.md", "test-runner.md", "researcher.md", "doc-writer.md"
    };

    /**
     * Seed default subagent declarations into {@code {workspace}/subagents/}.
     * Each file is copied from the classpath only when it doesn't already exist,
     * so user edits and deletions are never overwritten.
     *
     * @param workspacePath the workspace directory
     */
    public static void initSubagents(Path workspacePath) {
        Path subagentsDir = workspacePath.resolve("subagents");
        for (String name : SUBAGENT_SPECS) {
            Path target = subagentsDir.resolve(name);
            if (Files.exists(target)) {
                continue;
            }
            try {
                Files.createDirectories(subagentsDir);
                try (InputStream is = AgentUtils.class.getResourceAsStream("/workspace/subagents/" + name)) {
                    if (is != null) {
                        Files.copy(is, target, StandardCopyOption.REPLACE_EXISTING);
                        log.info("Seeded subagent declaration: {}", name);
                    } else {
                        log.warn("Subagent declaration resource missing: {}", name);
                    }
                }
            } catch (IOException e) {
                log.warn("Failed to seed subagent declaration {}: {}", name, e.getMessage());
            }
        }
    }
}
