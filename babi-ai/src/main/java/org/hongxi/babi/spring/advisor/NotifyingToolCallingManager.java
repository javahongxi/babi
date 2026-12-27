package org.hongxi.babi.spring.advisor;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.hongxi.babi.spring.eventbus.ToolEventBus;
import org.hongxi.babi.spring.util.SessionContextHolder;
import org.hongxi.babi.spring.service.BabiService;
import org.springframework.ai.model.tool.internal.ToolCallReactiveContextHolder;
import reactor.util.context.ContextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A {@link ToolCallingManager} decorator that publishes tool-call events
 * to the {@link ToolEventBus} before delegating execution to the wrapped manager.
 *
 * <p>This replaces AgentScope's {@code ToolNotificationMiddleware} which is not
 * available in Spring AI 2.0. The {@code ToolCallingAdvisor} calls
 * {@link #executeToolCalls(Prompt, ChatResponse)} for each tool-call round,
 * giving us the perfect interception point.
 *
 * <p>The session ID is read from {@link SessionContextHolder} (ThreadLocal),
 * which is set by {@code BabiService} before invoking the ChatClient.
 */
public class NotifyingToolCallingManager implements ToolCallingManager {

    private static final Logger log = LoggerFactory.getLogger(NotifyingToolCallingManager.class);
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final ToolCallingManager delegate;
    private final ToolEventBus eventBus;
    private final PendingConfirmationRegistry confirmationRegistry;

    public NotifyingToolCallingManager(ToolCallingManager delegate, ToolEventBus eventBus,
            PendingConfirmationRegistry confirmationRegistry) {
        this.delegate = delegate;
        this.eventBus = eventBus;
        this.confirmationRegistry = confirmationRegistry;
    }

    @Override
    public @NonNull List<ToolDefinition> resolveToolDefinitions(@NonNull ToolCallingChatOptions chatOptions) {
        return delegate.resolveToolDefinitions(chatOptions);
    }

    @Override
    public @NonNull ToolExecutionResult executeToolCalls(@NonNull Prompt prompt, @NonNull ChatResponse chatResponse) {
        publishToolCallEvents(chatResponse);
        try {
            ToolExecutionResult result = delegate.executeToolCalls(prompt, chatResponse);
            publishToolResultEvents(chatResponse, ToolEventBus.ToolState.SUCCESS);
            return result;
        } catch (ToolCallConfirmationRequiredException e) {
            // Spring AI 2.1 requiresConfirmation paused the batch: none of the calls ran.
            // Stash the prompt (carries tool callbacks) + reply so the resume endpoint can
            // re-run with the user's decisions, and notify the frontend per pending call.
            registerConfirmation(prompt, chatResponse, e);
            throw e;
        } catch (Exception e) {
            publishToolResultEvents(chatResponse, resolveToolState(e));
            throw e;
        }
    }

    /**
     * Resume path: delegate a confirmation-decided batch to the wrapped manager. The
     * interface default throws {@code UnsupportedOperationException}, so this override is
     * required for the resume endpoint to actually run the allowed tools.
     */
    @Override
    public @NonNull ToolExecutionResult executeToolCalls(@NonNull Prompt prompt, @NonNull ChatResponse chatResponse,
            @NonNull ToolCallDecisions decisions) {
        ToolExecutionResult result = delegate.executeToolCalls(prompt, chatResponse, decisions);
        publishResumedResults(chatResponse, decisions);
        return result;
    }

    /**
     * After a resumed batch runs, publish a SUCCESS {@code TOOL_RESULT} for each allowed
     * call so the frontend bubble (which already showed the TOOL_CALL before the pause)
     * resolves to a completed state. Denied calls ran nothing and are left unreported.
     */
    private void publishResumedResults(ChatResponse chatResponse, ToolCallDecisions decisions) {
        String sessionId = resolveSessionId();
        if (sessionId == null || chatResponse == null) {
            return;
        }
        for (Generation generation : chatResponse.getResults()) {
            AssistantMessage assistantMessage = generation.getOutput();
            List<AssistantMessage.ToolCall> toolCalls = assistantMessage.getToolCalls();
            List<String> keys = ToolCallDecisions.toolCallKeys(assistantMessage);
            for (int i = 0; i < toolCalls.size() && i < keys.size(); i++) {
                ToolCallDecision decision = decisions.decisionOn(keys.get(i));
                if (decision == null || !decision.allowed()) {
                    continue;
                }
                try {
                    eventBus.publish(ToolEventBus.ToolEvent.toolResult(
                            sessionId, toolCalls.get(i).name(), ToolEventBus.ToolState.SUCCESS));
                } catch (Exception e) {
                    log.debug("Failed to publish resumed tool result for {}: {}",
                            toolCalls.get(i).name(), e.getMessage());
                }
            }
        }
    }

    /**
     * Record a paused batch in the {@link PendingConfirmationRegistry} and publish a
     * {@code TOOL_CONFIRM} event for each call that waits for a decision.
     */
    private void registerConfirmation(Prompt prompt, ChatResponse chatResponse,
            ToolCallConfirmationRequiredException e) {
        String sessionId = resolveSessionId();
        if (sessionId == null || chatResponse == null) {
            return;
        }
        Set<String> awaiting = new HashSet<>(e.getToolCallIds());
        List<PendingConfirmationRegistry.PendingToolCall> calls = new ArrayList<>();
        for (Generation generation : chatResponse.getResults()) {
            AssistantMessage assistantMessage = generation.getOutput();
            List<AssistantMessage.ToolCall> toolCalls = assistantMessage.getToolCalls();
            List<String> keys = ToolCallDecisions.toolCallKeys(assistantMessage);
            for (int i = 0; i < toolCalls.size() && i < keys.size(); i++) {
                String key = keys.get(i);
                if (!awaiting.contains(key)) {
                    continue;
                }
                AssistantMessage.ToolCall tc = toolCalls.get(i);
                calls.add(new PendingConfirmationRegistry.PendingToolCall(key, tc.name(), tc.arguments()));
                try {
                    eventBus.publish(ToolEventBus.ToolEvent.toolConfirm(
                            sessionId, tc.name(), parseArguments(tc.arguments()), key));
                } catch (Exception ex) {
                    log.debug("Failed to publish TOOL_CONFIRM event for {}: {}", tc.name(), ex.getMessage());
                }
            }
        }
        confirmationRegistry.put(sessionId, new PendingConfirmationRegistry.PendingConfirmation(
                prompt, chatResponse, e.getToolCallIds(), calls));
        log.info("Paused session {} awaiting confirmation for tool calls: {}", sessionId, e.getToolCallIds());
    }

    /**
     * Resolve the session ID by checking multiple propagation mechanisms:
     * <ol>
     *   <li>Reactor Context (via {@link ToolCallReactiveContextHolder}) — for streaming mode
     *       where tool execution runs on a different thread</li>
     *   <li>{@link SessionContextHolder} (ThreadLocal) — for synchronous (blocking) mode</li>
     * </ol>
     */
    private String resolveSessionId() {
        // 1. Try Reactor Context (set by ToolCallingAdvisor on the tool-execution thread)
        try {
            ContextView ctx = ToolCallReactiveContextHolder.getContext();
            if (ctx.hasKey(BabiService.SESSION_ID_CTX_KEY)) {
                return ctx.get(BabiService.SESSION_ID_CTX_KEY);
            }
        } catch (Exception ignored) {
            // ToolCallReactiveContextHolder may throw if not set
        }
        // 2. Fall back to ThreadLocal (works for synchronous call path)
        return SessionContextHolder.getSessionId();
    }

    /**
     * Extract tool calls from the chat response and publish each as a ToolEvent.
     */
    private void publishToolCallEvents(ChatResponse chatResponse) {
        String sessionId = resolveSessionId();
        if (sessionId == null || chatResponse == null) {
            return;
        }

        for (Generation generation : chatResponse.getResults()) {
            AssistantMessage assistantMessage = generation.getOutput();
            for (AssistantMessage.ToolCall toolCall : assistantMessage.getToolCalls()) {
                String toolName = toolCall.name();
                Map<String, Object> inputData = parseArguments(toolCall.arguments());
                try {
                    eventBus.publish(ToolEventBus.ToolEvent.toolCall(sessionId, toolName, inputData));
                    log.debug("Published TOOL_CALL event: session={}, tool={}", sessionId, toolName);
                } catch (Exception e) {
                    log.debug("Failed to publish tool event for {}: {}", toolName, e.getMessage());
                }
            }
        }
    }

    /**
     * Publish tool result events after tool execution completes.
     */
    private void publishToolResultEvents(ChatResponse chatResponse, ToolEventBus.ToolState resultState) {
        String sessionId = resolveSessionId();
        if (sessionId == null || chatResponse == null) {
            return;
        }

        for (Generation generation : chatResponse.getResults()) {
            AssistantMessage assistantMessage = generation.getOutput();
            for (AssistantMessage.ToolCall toolCall : assistantMessage.getToolCalls()) {
                String toolName = toolCall.name();
                try {
                    eventBus.publish(ToolEventBus.ToolEvent.toolResult(sessionId, toolName, resultState));
                    log.debug("Published TOOL_RESULT event: session={}, tool={}, state={}",
                            sessionId, toolName, resultState);
                } catch (Exception e) {
                    log.debug("Failed to publish tool result for {}: {}", toolName, e.getMessage());
                }
            }
        }
    }

    /**
     * Resolve the tool execution state from the exception.
     * <ul>
     *   <li>{@link InterruptedException} or {@link java.util.concurrent.CancellationException}
     *       (or in cause chain) → {@link ToolEventBus.ToolState#INTERRUPTED}</li>
     *   <li>Other exception → {@link ToolEventBus.ToolState#ERROR}</li>
     * </ul>
     */
    private static ToolEventBus.ToolState resolveToolState(Exception e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof InterruptedException
                    || cause instanceof java.util.concurrent.CancellationException) {
                return ToolEventBus.ToolState.INTERRUPTED;
            }
            cause = cause.getCause();
        }
        return ToolEventBus.ToolState.ERROR;
    }

    private static Map<String, Object> parseArguments(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            return Map.of();
        }
        try {
            return MAPPER.readValue(arguments, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception e) {
            return Map.of("raw", arguments);
        }
    }
}
