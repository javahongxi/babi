package org.hongxi.babi.spring.controller;

import org.hongxi.babi.spring.eventbus.ToolEventBus;
import org.hongxi.babi.spring.memory.MemoryStore;
import org.hongxi.babi.spring.service.BabiService;
import org.hongxi.babi.spring.util.AgentUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Web API for the Babi Agent (Spring AI 2.1 edition).
 *
 * <p>Provides SSE streaming chat and session management endpoints.
 * Tool-call notifications are delivered via {@link ToolEventBus}; the SSE
 * event protocol (token / reasoning / tool_call / tool_result / subagent /
 * done) matches what babi-ui expects.
 *
 * <p>Endpoints:
 * <ul>
 *   <li>{@code GET /api/chat/stream} — SSE streaming (query params: message, sessionId)</li>
 *   <li>{@code POST /api/chat/stream} — SSE streaming (JSON body: {message, sessionId})</li>
 *   <li>{@code GET /api/chat/send} — synchronous reply</li>
 *   <li>{@code POST /api/chat/interrupt} — stop an in-flight generation</li>
 *   <li>{@code DELETE /api/chat/session} — delete a session</li>
 *   <li>{@code GET /api/chat/memory} — read the workspace's long-term memory</li>
 *   <li>{@code DELETE /api/chat/memory} — clear the workspace's long-term memory</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/chat")
public class BabiAgentController {

    private static final Logger log = LoggerFactory.getLogger(BabiAgentController.class);
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final BabiService babiService;
    private final ToolEventBus toolEventBus;
    private final MemoryStore memoryStore;

    /** Tracks in-flight requests per session to prevent duplicate message processing. */
    private final Set<String> activeSessions = ConcurrentHashMap.newKeySet();

    public BabiAgentController(BabiService babiService, ToolEventBus toolEventBus, MemoryStore memoryStore) {
        this.babiService = babiService;
        this.toolEventBus = toolEventBus;
        this.memoryStore = memoryStore;
    }

    /**
     * SSE streaming chat endpoint.
     *
     * <p>Merges two reactive streams:
     * <ol>
     *   <li>toolEvents — tool call notifications from ToolEventBus</li>
     *   <li>agentEvents — text/reasoning deltas from BabiService.streamChat()</li>
     * </ol>
     */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> streamChatGet(
            @RequestParam String message,
            @RequestParam(defaultValue = "default") String sessionId,
            @RequestParam(required = false) String model) {
        return doStreamChat(message, sessionId, model);
    }

    /**
     * SSE streaming chat endpoint (POST with JSON body).
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> streamChatPost(@RequestBody Map<String, String> body) {
        String message = body.getOrDefault("message", "");
        String sessionId = body.getOrDefault("sessionId", "default");
        String model = body.get("model");
        return doStreamChat(message, sessionId, model);
    }

    private Flux<ServerSentEvent<String>> doStreamChat(String message, String sessionId, String model) {
        log.debug(">>> streamChat: message='{}', sessionId='{}'", message, sessionId);

        if (!activeSessions.add(sessionId)) {
            log.warn(">>> DUPLICATE request rejected: sessionId='{}'", sessionId);
            return Flux.just(sse("done", Map.of("type", "done", "duplicate", true)));
        }

        return buildMergedStream(sessionId, () -> babiService.streamChat(message, sessionId, model));
    }

    /**
     * Resume a paused tool-call batch (Spring AI 2.1 {@code requiresConfirmation}).
     *
     * <p>Body: {@code {sessionId, model?, decisions:[{id, allowed, message?}]}}. Allowed
     * calls run, denied calls answer the model with their message, then the turn continues
     * and streams exactly like {@code /stream}.
     */
    @PostMapping(value = "/confirm/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> confirmStream(@RequestBody Map<String, Object> body) {
        String sessionId = String.valueOf(body.getOrDefault("sessionId", "default"));
        Object modelObj = body.get("model");
        String model = modelObj != null ? String.valueOf(modelObj) : null;
        List<ToolCallDecision> decisions = parseDecisions(body.get("decisions"));
        log.info(">>> confirmStream: sessionId='{}', decisions={}", sessionId, decisions.size());

        if (decisions.isEmpty()) {
            return Flux.just(sse("done", Map.of("type", "done", "error", "no decisions provided")));
        }
        if (!activeSessions.add(sessionId)) {
            log.warn(">>> DUPLICATE confirm rejected: sessionId='{}'", sessionId);
            return Flux.just(sse("done", Map.of("type", "done", "duplicate", true)));
        }
        ToolCallDecisions toolCallDecisions = new ToolCallDecisions(decisions);
        return buildMergedStream(sessionId, () -> babiService.resume(sessionId, toolCallDecisions, model));
    }

    /** Parse decision entries from the confirm request body; unknown ids are ignored. */
    @SuppressWarnings("unchecked")
    private static List<ToolCallDecision> parseDecisions(Object raw) {
        List<ToolCallDecision> decisions = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return decisions;
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) {
                continue;
            }
            Map<String, Object> map = (Map<String, Object>) m;
            Object idObj = map.getOrDefault("id", map.get("key"));
            if (idObj == null) {
                continue;
            }
            String id = String.valueOf(idObj);
            boolean allowed = Boolean.parseBoolean(String.valueOf(map.getOrDefault("allowed", "false")));
            Object msgObj = map.get("message");
            String message = msgObj != null ? String.valueOf(msgObj) : null;
            if (allowed) {
                decisions.add(ToolCallDecision.allow(id));
            } else if (message != null && !message.isBlank()) {
                decisions.add(ToolCallDecision.deny(id, message));
            } else {
                decisions.add(ToolCallDecision.deny(id));
            }
        }
        return decisions;
    }

    /**
     * Merge the tool-event stream (from {@link ToolEventBus}) with the agent response
     * stream into a single SSE feed. The agent stream is supplied lazily so both the
     * normal chat path and the confirmation-resume path share this assembly.
     */
    private Flux<ServerSentEvent<String>> buildMergedStream(String sessionId, Supplier<Flux<ChatResponse>> agentStream) {
        // 1. Tool events stream — published by NotifyingToolCallingManager around each tool call
        Flux<ServerSentEvent<String>> toolEvents = Flux.defer(() ->
                toolEventBus.subscribe(sessionId)
                        .map(event -> {
                            if ("TOOL_RESULT".equals(event.eventType())) {
                                String state = event.state() != null ? event.state().name() : "UNKNOWN";
                                return sse("tool_result", Map.of(
                                        "type", "tool_result",
                                        "tool", event.toolName() != null ? event.toolName() : "unknown",
                                        "state", state));
                            } else if ("TOOL_CONFIRM".equals(event.eventType())) {
                                Map<String, Object> data = new LinkedHashMap<>();
                                data.put("type", "tool_confirm");
                                data.put("tool", event.toolName() != null ? event.toolName() : "unknown");
                                Object key = event.data() != null ? event.data().get("confirmKey") : null;
                                if (key != null) {
                                    data.put("confirmKey", key);
                                }
                                if (event.data() != null) {
                                    Map<String, Object> input = new LinkedHashMap<>(event.data());
                                    input.remove("confirmKey");
                                    data.put("toolInput", toJson(input));
                                }
                                return sse("tool_confirm", data);
                            } else if ("SUBAGENT".equals(event.eventType())) {
                                Map<String, Object> data = new LinkedHashMap<>();
                                data.put("type", "subagent");
                                data.put("tool", event.toolName() != null ? event.toolName() : "unknown");
                                data.put("agent", resolveSubagentName(event.data()));
                                Object task = event.data() != null ? event.data().get("task") : null;
                                if (task != null) {
                                    data.put("task", AgentUtils.truncate(String.valueOf(task), 120));
                                }
                                return sse("subagent", data);
                            } else {
                                Map<String, Object> data = new LinkedHashMap<>();
                                data.put("type", "tool_call");
                                data.put("tool", event.toolName() != null ? event.toolName() : "unknown");
                                if (event.data() != null) {
                                    data.put("toolInput", toJson(event.data()));
                                }
                                return sse("tool_call", data);
                            }
                        })
        );

        // 2. Agent response stream (ToolCallingAdvisor runs the ReAct loop internally).
        //    Reasoning arrives as ordered MessageParts (2.1), text as deltas.
        Flux<ServerSentEvent<String>> agentEvents = Flux.<ServerSentEvent<String>>create(sink -> {
            try {
                Disposable disposable = agentStream.get()
                        .doOnNext(chatResponse -> {
                            if (sink.isCancelled()) return;
                            for (Generation gen : chatResponse.getResults()) {
                                AssistantMessage am = gen.getOutput();
                                // Reasoning parts first — the model interleaves thinking before text
                                for (ReasoningPart part : am.getReasoning()) {
                                    String r = part.text();
                                    if (r != null && !r.isEmpty()) {
                                        sink.next(sse("reasoning", Map.of("type", "reasoning", "data", r)));
                                    }
                                }
                                String text = am.getText();
                                if (text != null && !text.isEmpty()) {
                                    sink.next(sse("token", Map.of("type", "token", "data", text)));
                                }
                            }
                        })
                        .doOnComplete(() -> {
                            if (!sink.isCancelled()) {
                                sink.next(sse("done", Map.of("type", "done")));
                                sink.complete();
                            }
                        })
                        .doOnError(e -> {
                            if (!sink.isCancelled()) {
                                if (isClientCancellation(e)) {
                                    log.debug("Client disconnected during streaming: {}", e.getMessage());
                                    sink.complete();
                                } else {
                                    log.error("Streaming error: {}", e.getMessage(), e);
                                    sink.error(e);
                                }
                            }
                        })
                        .subscribe();
                // Register subscription for interrupt support
                babiService.registerSubscription(sessionId, disposable);
                // Clean up subscription when sink is cancelled
                sink.onDispose(() -> {
                    if (!disposable.isDisposed()) {
                        disposable.dispose();
                    }
                });
            } catch (Exception e) {
                log.error("Failed to start streaming: {}", e.getMessage(), e);
                sink.error(e);
            }
        }).subscribeOn(Schedulers.boundedElastic());

        // 3. Merge tool events + agent events — agent completion ends the tool stream too.
        // IMPORTANT: agentEvents must be shared() to avoid double subscription; each
        // subscription would trigger a new chat invocation.
        Flux<ServerSentEvent<String>> sharedAgentEvents = agentEvents.share();
        return Flux.merge(
                toolEvents.takeUntilOther(sharedAgentEvents.then()),
                sharedAgentEvents
        ).doFinally(sig -> activeSessions.remove(sessionId));
    }

    /**
     * Interrupt an in-flight request for a specific session.
     * This disposes the subscription and interrupts the thread to stop LLM token generation.
     */
    @PostMapping("/interrupt")
    public Mono<Map<String, String>> interrupt(
            @RequestParam(defaultValue = "default") String sessionId) {
        log.info("Interrupting session: {}", sessionId);
        babiService.interrupt(sessionId);
        return Mono.just(Map.of("status", "ok", "message", "Session '" + sessionId + "' interrupted"));
    }

    /**
     * Synchronous chat endpoint.
     */
    @GetMapping("/send")
    public Mono<String> sendChat(
            @RequestParam String message,
            @RequestParam(defaultValue = "default") String sessionId,
            @RequestParam(required = false) String model) {
        if (!activeSessions.add(sessionId)) {
            return Mono.just("");
        }
        return Mono.fromCallable(() -> babiService.chat(message, sessionId, model))
                .subscribeOn(Schedulers.boundedElastic())
                .doFinally(sig -> activeSessions.remove(sessionId));
    }

    /**
     * Delete a session and its persisted event log.
     */
    @DeleteMapping("/session")
    public Mono<Map<String, String>> deleteSession(@RequestParam String sessionId) {
        babiService.clearMemory(sessionId);
        activeSessions.remove(sessionId);
        return Mono.just(Map.of("status", "ok", "message", "Session '" + sessionId + "' deleted"));
    }

    /**
     * Read the workspace's long-term memory: the curated MEMORY.md the agent is injected
     * with, plus the daily journals it searches. One store for every session, so the user
     * can audit exactly what the agent remembers about them.
     */
    @GetMapping("/memory")
    public Mono<Map<String, Object>> getMemory() {
        return Mono.fromCallable(() -> {
            String content = memoryStore.readMemory();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("path", memoryStore.memoryPath().toString());
            body.put("exists", !content.isBlank());
            body.put("content", content);
            body.put("journals", memoryStore.listJournals());
            return body;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * Clear long-term memory (MEMORY.md and every daily journal). It is shared across
     * sessions, so this affects them all; conversation history is separate — that is
     * {@code DELETE /api/chat/session}. The legacy {@code sessionId} query parameter is
     * accepted and ignored.
     */
    @DeleteMapping("/memory")
    public Mono<Map<String, String>> deleteMemory() {
        int removed = memoryStore.clear();
        if (removed > 0) {
            log.info("Memory cleared: {} file(s)", removed);
            return Mono.just(Map.of("status", "ok",
                    "message", "Cleared " + removed + " memory file(s)"));
        }
        return Mono.just(Map.of("status", "ok", "message", "No memory to clear"));
    }

    /**
     * Extract a display name from subagent tool input: label &gt; agent_id &gt; task_id &gt; "subagent".
     */
    private static String resolveSubagentName(Map<String, Object> input) {
        if (input != null) {
            for (String key : new String[]{"label", "agent_id", "task_id"}) {
                Object v = input.get(key);
                if (v instanceof String s && !s.isBlank()) {
                    return s;
                }
            }
        }
        return "subagent";
    }

    private static ServerSentEvent<String> sse(String eventType, Object data) {
        return ServerSentEvent.<String>builder()
                .event(eventType)
                .data(toJson(data))
                .build();
    }

    private static String toJson(Object obj) {
        try {
            return MAPPER.writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }

    /**
     * Check whether the exception was caused by the client disconnecting
     * (e.g. browser tab closed, network drop).
     */
    private static boolean isClientCancellation(Throwable e) {
        while (e != null) {
            if (e instanceof InterruptedException) {
                return true;
            }
            String name = e.getClass().getName();
            if (name.contains("CancelException") || name.contains("CancellationException")) {
                return true;
            }
            String msg = e.getMessage();
            if (msg != null && (msg.contains("Broken pipe")
                    || msg.contains("Connection reset")
                    || msg.contains("Connection prematurely closed")
                    || msg.contains("Cancelled")
                    || msg.contains("cancelled"))) {
                return true;
            }
            e = e.getCause();
        }
        return false;
    }
}
