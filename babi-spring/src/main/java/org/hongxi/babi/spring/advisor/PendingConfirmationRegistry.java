package org.hongxi.babi.spring.advisor;

import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory holder for tool-call batches paused by Spring AI 2.1's
 * {@code requiresConfirmation} mechanism.
 *
 * <p>When {@link org.springframework.ai.model.tool.DefaultToolCallingManager} refuses to
 * run a confirmation-required tool, it throws
 * {@link org.springframework.ai.model.tool.ToolCallConfirmationRequiredException}. The
 * {@link NotifyingToolCallingManager} intercepts it and stores the exact {@link Prompt}
 * (which carries the resolved tool callbacks) and {@link ChatResponse} (the model's reply
 * holding the pending tool calls) here, keyed by session id.
 *
 * <p>The resume endpoint reads the entry back, builds {@link org.springframework.ai.model.tool.ToolCallDecisions}
 * from the user's answers, and runs the batch through
 * {@code ToolCallingManager.executeToolCalls(prompt, chatResponse, decisions)}. Entries
 * are short-lived (consumed once on resume) and are cleared when a session is deleted.
 */
public class PendingConfirmationRegistry {

    /** One paused tool-call batch awaiting a person's decision. */
    public record PendingConfirmation(
            Prompt prompt,
            ChatResponse chatResponse,
            List<String> awaitingKeys,
            List<PendingToolCall> calls) {
    }

    /** A single tool call within a paused batch, described for the confirmation UI. */
    public record PendingToolCall(String key, String name, String arguments) {
    }

    private final Map<String, PendingConfirmation> pending = new ConcurrentHashMap<>();

    public void put(String sessionId, PendingConfirmation confirmation) {
        if (sessionId != null && confirmation != null) {
            pending.put(sessionId, confirmation);
        }
    }

    public PendingConfirmation get(String sessionId) {
        return sessionId == null ? null : pending.get(sessionId);
    }

    public PendingConfirmation remove(String sessionId) {
        return sessionId == null ? null : pending.remove(sessionId);
    }

    public boolean has(String sessionId) {
        return sessionId != null && pending.containsKey(sessionId);
    }
}
