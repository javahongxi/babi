package org.hongxi.babi.spring.im;

import org.hongxi.babi.im.protocol.AgentDeltaKind;
import org.hongxi.babi.im.protocol.AgentEndStatus;
import org.hongxi.babi.im.protocol.ToolDecision;
import org.hongxi.babi.im.protocol.ToolEventType;
import org.hongxi.babi.im.spi.AgentEventListener;
import org.hongxi.babi.im.spi.AgentGateway;
import org.hongxi.babi.im.spi.AgentResumeRequest;
import org.hongxi.babi.im.spi.AgentToolEvent;
import org.hongxi.babi.im.spi.AgentTurn;
import org.hongxi.babi.im.spi.AgentTurnRequest;
import org.hongxi.babi.spring.eventbus.ToolEventBus;
import org.hongxi.babi.spring.service.BabiService;
import org.hongxi.babi.spring.util.AgentUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AI 侧对 {@link AgentGateway} 的实现：把 {@link BabiService} 的流式输出与
 * {@link ToolEventBus} 的工具事件翻译成 IM 的 {@link AgentEventListener} 回调。
 *
 * <p><b>语义对齐</b>：这里只负责"过程"，不负责"结果"。回调里没有任何落库或 seq 的概念——
 * 增量、工具事件、结束信号都经 IM 侧转成瞬时帧；Agent 回复的完整正文由
 * {@code AgentTurnCoordinator} 在收到 {@link AgentEventListener#onEnd} 后一次性落库，
 * 以 {@code origin=AGENT} 进入与用户消息相同的 serverSeq 流。
 *
 * <p><b>线程</b>：{@link #start} / {@link #resume} 由 IM 的 agent 线程调用，本类立即返回；
 * 真正的订阅被 {@code defer + subscribeOn(boundedElastic)} 推到 elastic 线程上，与 SSE 路径
 * 完全一致——这样 {@code BabiService} 记录的会话线程才能被 {@code interrupt} 命中，
 * {@code SessionContextHolder} 的 ThreadLocal 也落在正确的线程上。
 *
 * <p><b>取消</b>：{@link AgentTurn#cancel()} 之后不再回调 {@code onEnd}，收尾由 IM 侧负责，
 * 避免"已中断"与"正常结束"重复结束同一轮。
 *
 * <p><b>暂停判定</b>：{@code requiresConfirmation} 暂停**不会**以异常结束流——Spring AI 的
 * {@code ToolCallingAdvisor} 会吞掉 {@code ToolCallConfirmationRequiredException} 并正常完成，
 * 真正的信号是 {@code ToolEventBus} 上先发出的 {@code TOOL_CONFIRM} 事件。因此本类以
 * "本段是否收到过 {@code TOOL_CONFIRM}" 为准，把这一段判为
 * {@link AgentEndStatus#AWAITING_CONFIRMATION}，异常判定只作为兜底。
 */
public class BabiAgentGateway implements AgentGateway {

    private static final Logger log = LoggerFactory.getLogger(BabiAgentGateway.class);

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** 子 agent 任务摘要的最大长度，与 SSE 侧保持一致。 */
    private static final int SUBAGENT_TASK_MAX_CHARS = 120;

    private final BabiService babiService;
    private final ToolEventBus toolEventBus;

    public BabiAgentGateway(BabiService babiService, ToolEventBus toolEventBus) {
        this.babiService = babiService;
        this.toolEventBus = toolEventBus;
    }

    @Override
    public AgentTurn start(AgentTurnRequest request, AgentEventListener listener) {
        String sessionId = request.conversationId();
        log.debug("Agent turn start: session={}, triggerMsgId={}", sessionId, request.triggerMsgId());
        Flux<ChatResponse> stream = Flux.defer(() ->
                babiService.streamChat(request.content(), sessionId, request.model()));
        return subscribe(sessionId, stream, listener);
    }

    @Override
    public AgentTurn resume(AgentResumeRequest request, AgentEventListener listener) {
        String sessionId = request.conversationId();
        ToolCallDecisions decisions = toToolCallDecisions(request.decisions());
        log.debug("Agent turn resume: session={}, decisions={}", sessionId, decisions.decisions().size());
        Flux<ChatResponse> stream = Flux.defer(() ->
                babiService.resume(sessionId, decisions, request.model()));
        return subscribe(sessionId, stream, listener);
    }

    /**
     * 订阅一段输出：先订阅工具事件，再订阅正文流。
     *
     * <p>顺序不能反——工具事件在正文流的订阅过程中就会产生（ReAct 循环内部），
     * 晚订阅会漏掉 {@code TOOL_CALL} / {@code TOOL_CONFIRM}。
     */
    private AgentTurn subscribe(String sessionId, Flux<ChatResponse> stream, AgentEventListener listener) {
        Segment segment = new Segment(sessionId, listener);
        try {
            segment.toolEvents = toolEventBus.subscribe(sessionId)
                    .subscribe(segment::onToolEvent,
                            e -> log.warn("Tool event stream failed for session {}: {}", sessionId, e.getMessage()));
            segment.chat = stream
                    .subscribeOn(Schedulers.boundedElastic())
                    .doFinally(signal -> segment.disposeToolEvents())
                    .subscribe(segment::onChatResponse, segment::onError, segment::onComplete);
            // 同步完成时 doFinally 已经跑过，别把已结束的订阅又登记回去
            if (!segment.isEnded()) {
                babiService.registerSubscription(sessionId, segment.chat);
            }
        } catch (Exception e) {
            log.error("Failed to subscribe agent stream for session {}: {}", sessionId, e.getMessage(), e);
            segment.disposeToolEvents();
            segment.onError(e);
        }
        return segment;
    }

    /** 一段 Agent 输出（一次 start 或一次 resume）与其两个订阅。 */
    private final class Segment implements AgentTurn {

        private final String sessionId;
        private final AgentEventListener listener;
        private final AtomicBoolean ended = new AtomicBoolean();
        private final AtomicBoolean cancelled = new AtomicBoolean();

        /** 本段是否收到过 TOOL_CONFIRM（即被 requiresConfirmation 暂停）。 */
        private volatile boolean awaitingConfirmation;

        private volatile Disposable chat;
        private volatile Disposable toolEvents;

        private Segment(String sessionId, AgentEventListener listener) {
            this.sessionId = sessionId;
            this.listener = listener;
        }

        private boolean isEnded() {
            return ended.get();
        }

        private void onChatResponse(ChatResponse response) {
            if (cancelled.get() || response == null) {
                return;
            }
            for (Generation generation : response.getResults()) {
                AssistantMessage message = generation.getOutput();
                // 思考过程排在正文之前——模型会先思考再输出
                for (ReasoningPart part : message.getReasoning()) {
                    String reasoning = part.text();
                    if (reasoning != null && !reasoning.isEmpty()) {
                        listener.onDelta(AgentDeltaKind.REASONING, reasoning);
                    }
                }
                String text = message.getText();
                if (text != null && !text.isEmpty()) {
                    listener.onDelta(AgentDeltaKind.TEXT, text);
                }
            }
        }

        private void onToolEvent(ToolEventBus.ToolEvent event) {
            if (cancelled.get()) {
                return;
            }
            AgentToolEvent mapped = mapToolEvent(event);
            if (mapped == null) {
                return;
            }
            if (mapped.type() == ToolEventType.TOOL_CONFIRM) {
                awaitingConfirmation = true;
            }
            listener.onToolEvent(mapped);
        }

        private void onComplete() {
            // 暂停时流是正常完成的：先看本段有没有 TOOL_CONFIRM
            if (awaitingConfirmation) {
                end(AgentEndStatus.AWAITING_CONFIRMATION, null);
                return;
            }
            end(AgentEndStatus.COMPLETED, null);
        }

        private void onError(Throwable error) {
            if (cancelled.get()) {
                return;
            }
            if (hasCause(error, ToolCallConfirmationRequiredException.class) || awaitingConfirmation) {
                // requiresConfirmation 暂停：本段结束、整轮未结束，等客户端 AGENT_DECISION
                end(AgentEndStatus.AWAITING_CONFIRMATION, null);
                return;
            }
            if (isCancellation(error)) {
                log.debug("Agent stream cancelled for session {}: {}", sessionId, error.getMessage());
                end(AgentEndStatus.INTERRUPTED, null);
                return;
            }
            log.error("Agent stream failed for session {}: {}", sessionId, error.getMessage(), error);
            end(AgentEndStatus.ERROR, error.getMessage());
        }

        /** 每段至多回调一次 onEnd。 */
        private void end(AgentEndStatus status, String error) {
            if (ended.compareAndSet(false, true)) {
                listener.onEnd(status, error);
            }
        }

        private void disposeToolEvents() {
            Disposable disposable = toolEvents;
            if (disposable != null && !disposable.isDisposed()) {
                disposable.dispose();
            }
        }

        @Override
        public void cancel() {
            if (!cancelled.compareAndSet(false, true)) {
                return;
            }
            // 先置 ended，保证取消后不再有 onEnd 冒出来
            ended.set(true);
            disposeToolEvents();
            Disposable disposable = chat;
            if (disposable != null && !disposable.isDisposed()) {
                disposable.dispose();
            }
            // 与 SSE 路径一致：dispose 断掉订阅，interrupt 打断阻塞迭代以停止 token 生成
            babiService.interrupt(sessionId);
        }
    }

    private static AgentToolEvent mapToolEvent(ToolEventBus.ToolEvent event) {
        if (event == null) {
            return null;
        }
        String type = event.eventType();
        String tool = event.toolName();
        Map<String, Object> data = event.data();
        if ("TOOL_RESULT".equals(type)) {
            return new AgentToolEvent(ToolEventType.TOOL_RESULT, tool,
                    event.state() != null ? event.state().name() : "UNKNOWN", null, null, null, null);
        }
        if ("TOOL_CONFIRM".equals(type)) {
            Object key = data != null ? data.get("confirmKey") : null;
            Map<String, Object> input = data == null ? Map.of() : new LinkedHashMap<>(data);
            input.remove("confirmKey");
            return new AgentToolEvent(ToolEventType.TOOL_CONFIRM, tool, null,
                    key != null ? String.valueOf(key) : null, toJson(input), null, null);
        }
        if ("SUBAGENT".equals(type)) {
            Object task = data != null ? data.get("task") : null;
            return new AgentToolEvent(ToolEventType.SUBAGENT, tool, null, null, null,
                    resolveSubagentName(data),
                    task != null ? AgentUtils.truncate(String.valueOf(task), SUBAGENT_TASK_MAX_CHARS) : null);
        }
        return new AgentToolEvent(ToolEventType.TOOL_CALL, tool, null, null, toJson(data), null, null);
    }

    private static ToolCallDecisions toToolCallDecisions(List<ToolDecision> decisions) {
        List<ToolCallDecision> mapped = new ArrayList<>();
        if (decisions != null) {
            for (ToolDecision decision : decisions) {
                if (decision == null || decision.id() == null || decision.id().isBlank()) {
                    continue;
                }
                if (decision.allowed()) {
                    mapped.add(ToolCallDecision.allow(decision.id()));
                } else if (decision.message() != null && !decision.message().isBlank()) {
                    mapped.add(ToolCallDecision.deny(decision.id(), decision.message()));
                } else {
                    mapped.add(ToolCallDecision.deny(decision.id()));
                }
            }
        }
        return new ToolCallDecisions(mapped);
    }

    /** 子 agent 展示名：label &gt; agent_id &gt; task_id &gt; "subagent"，与 SSE 侧一致。 */
    private static String resolveSubagentName(Map<String, Object> input) {
        if (input != null) {
            for (String key : new String[]{"label", "agent_id", "task_id"}) {
                Object value = input.get(key);
                if (value instanceof String s && !s.isBlank()) {
                    return s;
                }
            }
        }
        return "subagent";
    }

    private static String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        Throwable current = throwable;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /** 客户端断开 / 订阅取消导致的终止，不算 Agent 出错。 */
    private static boolean isCancellation(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof InterruptedException
                    || current instanceof java.util.concurrent.CancellationException) {
                return true;
            }
            String name = current.getClass().getName();
            if (name.contains("CancelException") || name.contains("CancellationException")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
