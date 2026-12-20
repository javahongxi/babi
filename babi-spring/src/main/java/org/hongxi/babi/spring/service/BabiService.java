package org.hongxi.babi.spring.service;

import org.hongxi.babi.spring.advisor.PendingConfirmationRegistry;
import org.hongxi.babi.spring.session.JsonFileSessionRepository;
import org.hongxi.babi.spring.util.SessionContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.stereotype.Service;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Core service for the Babi Agent, wrapping Spring AI 2.1 ChatClient.
 *
 * <p>Provides streaming chat with an automatic ReAct tool-calling loop handled
 * by Spring AI's ToolCallingAdvisor (registered in AgentConfiguration).
 *
 * <p>Conversation history is managed through the Session API:
 * {@link SessionMemoryAdvisor} loads and appends session events per
 * {@code sessionId}, persisted by {@link JsonFileSessionRepository}.
 */
@Service
public class BabiService {

    private static final Logger log = LoggerFactory.getLogger(BabiService.class);

    /** Reactor Context key for propagating sessionId across thread boundaries. */
    public static final String SESSION_ID_CTX_KEY = "babi.sessionId";

    private final ChatClient chatClient;
    private final JsonFileSessionRepository sessionRepository;
    private final ToolCallingManager toolCallingManager;
    private final PendingConfirmationRegistry confirmationRegistry;
    /** Tracks active subscriptions per session for interrupt support */
    private final Map<String, Disposable> activeSubscriptions = new ConcurrentHashMap<>();
    /** Tracks active threads per session for thread interrupt */
    private final Map<String, Thread> activeThreads = new ConcurrentHashMap<>();

    public BabiService(ChatClient chatClient, JsonFileSessionRepository sessionRepository,
            ToolCallingManager toolCallingManager, PendingConfirmationRegistry confirmationRegistry) {
        this.chatClient = chatClient;
        this.sessionRepository = sessionRepository;
        this.toolCallingManager = toolCallingManager;
        this.confirmationRegistry = confirmationRegistry;
    }

    /**
     * Stream a chat response with automatic tool-calling ReAct loop.
     *
     * <p>Returns full {@link ChatResponse} objects so that the caller can
     * extract both text content and reasoning parts (2.1 MessagePart model).
     *
     * @param userMessage the user's input message
     * @param sessionId   session identifier for conversation isolation
     * @param model       optional model name override (null = use default)
     * @return Flux of ChatResponse objects
     */
    public Flux<ChatResponse> streamChat(String userMessage, String sessionId, String model) {
        log.debug("streamChat: message='{}', sessionId='{}', model='{}'", userMessage, sessionId, model);
        SessionContextHolder.setSessionId(sessionId);
        // Track current thread for interrupt support
        activeThreads.put(sessionId, Thread.currentThread());
        var promptSpec = chatClient.prompt()
                .user(userMessage)
                .advisors(a -> a.param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, sessionId));
        if (model != null && !model.isBlank()) {
            promptSpec.options(ToolCallingChatOptions.builder().model(model));
        }
        return promptSpec.stream()
                .chatResponse()
                .contextWrite(ctx -> ctx.put(SESSION_ID_CTX_KEY, sessionId))
                .doFinally(sig -> {
                    SessionContextHolder.clear();
                    activeThreads.remove(sessionId);
                    activeSubscriptions.remove(sessionId);
                    log.debug("Cleaned up session resources: {}", sessionId);
                });
    }

    /**
     * Resume a tool-call batch paused by {@code @Tool(requiresConfirmation=true)}.
     *
     * <p>Applies the user's {@link ToolCallDecisions} through the {@link ToolCallingManager}
     * (allowed calls run, denied calls answer the model with their deny message), then feeds
     * the resulting tool responses back through the {@link ChatClient} so the ReAct loop
     * continues and streams the final answer.
     *
     * @param sessionId session with a pending confirmation
     * @param decisions one decision per pending tool call, keyed by its confirm key
     * @param model     optional model name override (null = use default)
     * @return Flux of ChatResponse continuing the turn
     */
    public Flux<ChatResponse> resume(String sessionId, ToolCallDecisions decisions, String model) {
        log.debug("resume: sessionId='{}', decisions={}", sessionId, decisions.decisions().size());
        PendingConfirmationRegistry.PendingConfirmation pending = confirmationRegistry.remove(sessionId);
        if (pending == null) {
            return Flux.error(new IllegalStateException(
                    "No pending tool confirmation for session '" + sessionId + "'"));
        }
        // Run the batch with the user's decisions; the history ends with the tool responses.
        ToolExecutionResult result = toolCallingManager.executeToolCalls(
                pending.prompt(), pending.chatResponse(), decisions);
        List<Message> toolResponses = trailingToolResponses(result.conversationHistory());
        if (toolResponses.isEmpty()) {
            log.warn("Resume produced no tool responses for session {}", sessionId);
            return Flux.empty();
        }
        SessionContextHolder.setSessionId(sessionId);
        activeThreads.put(sessionId, Thread.currentThread());
        var promptSpec = chatClient.prompt()
                // SessionMemoryAdvisor already stored the paused assistant (tool-call) message,
                // so only the new tool responses go forward as this request's instructions.
                .messages(toolResponses)
                .advisors(a -> a.param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, sessionId));
        if (model != null && !model.isBlank()) {
            promptSpec.options(ToolCallingChatOptions.builder().model(model));
        }
        return promptSpec.stream()
                .chatResponse()
                .contextWrite(ctx -> ctx.put(SESSION_ID_CTX_KEY, sessionId))
                .doFinally(sig -> {
                    SessionContextHolder.clear();
                    activeThreads.remove(sessionId);
                    activeSubscriptions.remove(sessionId);
                    log.debug("Cleaned up resumed session resources: {}", sessionId);
                });
    }

    /** Trailing {@link ToolResponseMessage}s of a conversation (the just-run tool results). */
    private static List<Message> trailingToolResponses(List<Message> history) {
        List<Message> reversed = new ArrayList<>();
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i) instanceof ToolResponseMessage) {
                reversed.add(history.get(i));
            } else {
                break;
            }
        }
        java.util.Collections.reverse(reversed);
        return reversed;
    }

    /**
     * Register a disposable subscription for a session.
     * Called by the controller after subscribing to the stream.
     *
     * @param sessionId  session identifier
     * @param disposable the subscription to track
     */
    public void registerSubscription(String sessionId, Disposable disposable) {
        activeSubscriptions.put(sessionId, disposable);
    }

    /**
     * Interrupt an in-flight request for a specific session.
     * This disposes the subscription and interrupts the executing thread
     * to stop LLM token generation.
     *
     * @param sessionId session identifier to interrupt
     */
    public void interrupt(String sessionId) {
        log.info("Interrupting session: {}", sessionId);
        // Dispose the subscription to cancel the Flux
        Disposable disposable = activeSubscriptions.remove(sessionId);
        if (disposable != null && !disposable.isDisposed()) {
            disposable.dispose();
            log.debug("Disposed subscription for session: {}", sessionId);
        }
        // Interrupt the thread to stop the blocking stream iteration
        Thread thread = activeThreads.remove(sessionId);
        if (thread != null && thread.isAlive()) {
            thread.interrupt();
            log.debug("Interrupted thread for session: {}", sessionId);
        }
    }

    /**
     * Synchronous chat with automatic tool-calling ReAct loop.
     *
     * @param userMessage the user's input message
     * @param sessionId   session identifier for conversation isolation
     * @param model       optional model name override (null = use default)
     * @return full response text
     */
    public String chat(String userMessage, String sessionId, String model) {
        log.info("chat: message='{}', sessionId='{}', model='{}'", userMessage, sessionId, model);
        SessionContextHolder.setSessionId(sessionId);
        try {
            var promptSpec = chatClient.prompt()
                    .user(userMessage)
                    .advisors(a -> a.param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, sessionId));
            if (model != null && !model.isBlank()) {
                promptSpec.options(ToolCallingChatOptions.builder().model(model));
            }
            return promptSpec.call()
                    .content();
        } finally {
            SessionContextHolder.clear();
        }
    }

    /**
     * Clear the session (metadata + event log) for a given session id.
     */
    public void clearMemory(String sessionId) {
        confirmationRegistry.remove(sessionId);
        sessionRepository.delete(sessionId);
        log.info("Memory cleared for session: {}", sessionId);
    }
}
