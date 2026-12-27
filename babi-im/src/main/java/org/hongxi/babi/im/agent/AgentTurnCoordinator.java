package org.hongxi.babi.im.agent;

import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.codec.ImFrameType;
import org.hongxi.babi.im.codec.ImFlags;
import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.conversation.ConversationRegistry;
import org.hongxi.babi.im.message.AckTracker;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.protocol.AgentBeginBody;
import org.hongxi.babi.im.protocol.AgentDeltaBody;
import org.hongxi.babi.im.protocol.AgentDeltaKind;
import org.hongxi.babi.im.protocol.AgentEndBody;
import org.hongxi.babi.im.protocol.AgentEndStatus;
import org.hongxi.babi.im.protocol.ErrorCode;
import org.hongxi.babi.im.protocol.EventType;
import org.hongxi.babi.im.protocol.MessageEvent;
import org.hongxi.babi.im.protocol.MessageOrigin;
import org.hongxi.babi.im.protocol.ToolDecision;
import org.hongxi.babi.im.protocol.ToolEventBody;
import org.hongxi.babi.im.spi.AgentEventListener;
import org.hongxi.babi.im.spi.AgentGateway;
import org.hongxi.babi.im.spi.AgentResumeRequest;
import org.hongxi.babi.im.spi.AgentToolEvent;
import org.hongxi.babi.im.spi.AgentTurn;
import org.hongxi.babi.im.spi.AgentTurnRequest;
import org.hongxi.babi.im.server.ImProperties;
import org.hongxi.babi.im.store.AppendResult;
import org.hongxi.babi.im.store.MessageStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Agent 轮次协调器：把 AI 侧输出接入 IM 的消息流。
 *
 * <p><b>核心规则——瞬时帧承载过程，可靠帧承载结果。</b>
 * 流式增量与可靠投递的语义天然冲突：把每个 token 都当可靠帧会炸掉 seq、落库与重传，
 * 而增量本身又不可重放。这里按两条线分开：
 *
 * <ul>
 * <li><b>过程</b>（{@code AGENT_BEGIN} / {@code AGENT_DELTA} / {@code TOOL_EVENT} /
 *     {@code AGENT_END}）全部是 {@link ImFlags#TRANSIENT} 瞬时帧：帧头 seq 是 turn 内
 *     {@code streamSeq}（从 1 递增，客户端可据此发现空洞），<b>不占 serverSeq、不落库、
 *     不 ACK、不进 AckTracker、不参与 SYNC</b>，写不出就丢弃。</li>
 * <li><b>结果</b>：本轮结束时把累积文本作为 {@code MessageEvent(origin=AGENT,
 *     eventType=MSG_CREATED, msgId=turn.msgId)} 落库，拿到 serverSeq 后按
 *     {@code MSG_PUSH(NEED_ACK)} 可靠下发并记 pending——与用户消息走<b>同一条 serverSeq 流</b>、
 *     同一套 ACK / 重传 / SYNC 机制。</li>
 * </ul>
 *
 * <p>由此得到三条不变量：
 * <ol>
 * <li>丢任何过程帧都**不影响一致性**：最坏是客户端没看到流式过程，最终 {@code MSG_PUSH}
 *     或 {@code SYNC} 一定给出完整消息。</li>
 * <li>断线重连**不补过程帧**（增量不可重放），只补已落库的结果。</li>
 * <li>{@code msgId} 贯穿过程与结果：客户端按 msgId 折叠，delta 累积的临时气泡在收到同
 *     msgId 的 {@code MSG_PUSH} 后以落库内容为准，天然幂等去重。</li>
 * </ol>
 *
 * <p><b>线程</b>：本类所有可变状态只在单线程 {@code imExecutor} 上访问。AI 侧回调可能来自
 * Reactor 调度器线程，一律先投递回 {@code imExecutor} 再落库、写帧——因此下行顺序与
 * serverSeq 分配顺序都确定。{@code gateway.start/resume} 则在独立的 agent 线程上调用，
 * 避免 AI 侧的 ThreadLocal / 线程中断污染 {@code imExecutor}。
 *
 * <p><b>并发</b>：同一会话同一时刻只允许一轮（对齐 SSE 侧 {@code activeSessions} 的语义），
 * 已有活跃轮次时新的触发被忽略。
 */
public class AgentTurnCoordinator {

    private static final Logger log = LoggerFactory.getLogger(AgentTurnCoordinator.class);

    /** Agent 回复的正文类型。 */
    private static final String AGENT_CONTENT_TYPE = "markdown";

    private final AgentGateway gateway;
    private final ConversationRegistry conversationRegistry;
    private final MessageStore messageStore;
    private final AckTracker ackTracker;
    private final OutboundDispatcher dispatcher;
    private final Executor imExecutor;
    private final Executor agentExecutor;
    private final ImProperties properties;

    /** 进行中的轮次：conversationId → Turn。仅 imExecutor 访问。 */
    private final Map<String, Turn> turns = new HashMap<>();

    public AgentTurnCoordinator(AgentGateway gateway, ConversationRegistry conversationRegistry,
            MessageStore messageStore, AckTracker ackTracker, OutboundDispatcher dispatcher,
            Executor imExecutor, Executor agentExecutor, ImProperties properties) {
        this.gateway = gateway;
        this.conversationRegistry = conversationRegistry;
        this.messageStore = messageStore;
        this.ackTracker = ackTracker;
        this.dispatcher = dispatcher;
        this.imExecutor = imExecutor;
        this.agentExecutor = agentExecutor;
        this.properties = properties;
    }

    /**
     * 用户消息落库后的触发入口（调用线程：imExecutor）。
     *
     * <p>未启用 Agent、关闭自动触发或没有 gateway 实现时直接返回，IM 退化为纯消息系统。
     */
    public void onUserMessage(String conversationId, String content, String senderId, String triggerMsgId) {
        if (gateway == null || !properties.getAgent().isEnabled() || !properties.getAgent().isAutoInvoke()) {
            return;
        }
        if (conversationId == null || conversationId.isBlank() || content == null || content.isEmpty()) {
            return;
        }
        if (turns.containsKey(conversationId)) {
            log.info("Agent turn already active for conversation {}, ignoring new trigger", conversationId);
            return;
        }
        Turn turn = new Turn(conversationId, "m-" + UUID.randomUUID(), triggerMsgId);
        turns.put(conversationId, turn);
        broadcast(turn, ImFrameType.AGENT_BEGIN, new AgentBeginBody(
                conversationId, turn.msgId, agentId(), triggerMsgId, false));

        AgentTurnRequest request = new AgentTurnRequest(
                conversationId, content, senderId, triggerMsgId, resolveModel());
        agentExecutor.execute(() -> {
            try {
                turn.handle = gateway.start(request, listener(turn));
            } catch (Exception e) {
                log.error("Failed to start agent turn for conversation {}: {}", conversationId, e.getMessage(), e);
                submit(() -> finish(turn, AgentEndStatus.ERROR, e.getMessage()));
            }
        });
    }

    /**
     * 恢复被工具确认暂停的轮次（调用线程：imExecutor）。
     *
     * <p>以<b>同一 msgId</b> 重新 {@code AGENT_BEGIN}：暂停前后的文本拼成一条消息，
     * 最终只落库一次。
     */
    public void decide(Conn conn, String conversationId, List<ToolDecision> decisions) {
        Turn turn = conversationId == null ? null : turns.get(conversationId);
        if (turn == null || !turn.awaitingConfirmation) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME,
                    "no agent turn awaiting confirmation: " + conversationId, 0);
            return;
        }
        if (decisions == null || decisions.isEmpty()) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "decisions are required", 0);
            return;
        }
        turn.awaitingConfirmation = false;
        broadcast(turn, ImFrameType.AGENT_BEGIN, new AgentBeginBody(
                conversationId, turn.msgId, agentId(), turn.triggerMsgId, true));

        AgentResumeRequest request = new AgentResumeRequest(conversationId, decisions, resolveModel());
        agentExecutor.execute(() -> {
            try {
                turn.handle = gateway.resume(request, listener(turn));
            } catch (Exception e) {
                log.error("Failed to resume agent turn for conversation {}: {}", conversationId, e.getMessage(), e);
                submit(() -> finish(turn, AgentEndStatus.ERROR, e.getMessage()));
            }
        });
    }

    /** 中断进行中的轮次（调用线程：imExecutor）；已生成的内容仍会落库。 */
    public void interrupt(String conversationId) {
        Turn turn = conversationId == null ? null : turns.get(conversationId);
        if (turn == null) {
            log.debug("No active agent turn to interrupt for conversation {}", conversationId);
            return;
        }
        AgentTurn handle = turn.handle;
        if (handle != null) {
            try {
                handle.cancel();
            } catch (Exception e) {
                log.warn("Failed to cancel agent turn for conversation {}: {}", conversationId, e.getMessage());
            }
        }
        finish(turn, AgentEndStatus.INTERRUPTED, null);
    }

    private AgentEventListener listener(Turn turn) {
        return new AgentEventListener() {
            @Override
            public void onDelta(AgentDeltaKind kind, String text) {
                submit(() -> handleDelta(turn, kind, text));
            }

            @Override
            public void onToolEvent(AgentToolEvent event) {
                submit(() -> handleToolEvent(turn, event));
            }

            @Override
            public void onEnd(AgentEndStatus status, String error) {
                submit(() -> handleEnd(turn, status, error));
            }
        };
    }

    private void handleDelta(Turn turn, AgentDeltaKind kind, String text) {
        if (turn.finished || text == null || text.isEmpty()) {
            return;
        }
        if (kind == AgentDeltaKind.TEXT) {
            turn.text.append(text);
        }
        broadcast(turn, ImFrameType.AGENT_DELTA,
                new AgentDeltaBody(turn.conversationId, turn.msgId, kind, text));
    }

    private void handleToolEvent(Turn turn, AgentToolEvent event) {
        if (turn.finished) {
            return;
        }
        broadcast(turn, ImFrameType.TOOL_EVENT, new ToolEventBody(
                turn.conversationId, turn.msgId, event.type(), event.tool(), event.state(),
                event.confirmKey(), event.toolInput(), event.agent(), event.task()));
    }

    private void handleEnd(Turn turn, AgentEndStatus status, String error) {
        if (turn.finished) {
            return;
        }
        if (status == AgentEndStatus.AWAITING_CONFIRMATION) {
            // 本段结束但整轮未结束：等待客户端 AGENT_DECISION，不落库
            turn.awaitingConfirmation = true;
            broadcast(turn, ImFrameType.AGENT_END,
                    new AgentEndBody(turn.conversationId, turn.msgId, status, null));
            return;
        }
        finish(turn, status, error);
    }

    /** 收尾：发过程结束帧，然后把累积文本作为可靠消息落库并广播。 */
    private void finish(Turn turn, AgentEndStatus status, String error) {
        if (turn.finished) {
            return;
        }
        turn.finished = true;
        turns.remove(turn.conversationId, turn);
        broadcast(turn, ImFrameType.AGENT_END,
                new AgentEndBody(turn.conversationId, turn.msgId, status, error));

        if (turn.text.length() == 0) {
            log.info("Agent turn finished with no text: conversation={} msgId={} status={}",
                    turn.conversationId, turn.msgId, status);
            return;
        }

        // 结果帧：Agent 消息与用户消息共享同一条 serverSeq 流
        MessageEvent draft = new MessageEvent(
                0L,
                turn.msgId,
                turn.conversationId,
                EventType.MSG_CREATED,
                null,
                null,
                agentId(),
                MessageOrigin.AGENT,
                turn.text.toString(),
                AGENT_CONTENT_TYPE,
                System.currentTimeMillis());
        AppendResult result = messageStore.append(draft);
        MessageEvent stored = result.event();

        ImFrame push = dispatcher.frame(ImFrameType.MSG_PUSH, ImFlags.NEED_ACK, stored.serverSeq(), stored);
        for (Conn subscriber : conversationRegistry.subscribers(turn.conversationId)) {
            ackTracker.track(subscriber, stored);
            dispatcher.sendIfWritable(subscriber.channel(), push);
        }
        log.info("Agent message persisted: conversation={} msgId={} serverSeq={} status={} chars={}",
                turn.conversationId, turn.msgId, stored.serverSeq(), status, turn.text.length());
    }

    /** 过程帧：瞬时、turn 内 streamSeq、写不出就丢弃，不记账不重试。 */
    private void broadcast(Turn turn, ImFrameType type, Object body) {
        ImFrame frame = dispatcher.frame(type, ImFlags.TRANSIENT, ++turn.streamSeq, body);
        for (Conn subscriber : conversationRegistry.subscribers(turn.conversationId)) {
            dispatcher.sendIfWritable(subscriber.channel(), frame);
        }
    }

    private void submit(Runnable task) {
        try {
            imExecutor.execute(task);
        } catch (RejectedExecutionException e) {
            log.debug("imExecutor already shut down, dropping agent event");
        }
    }

    private String agentId() {
        return properties.getAgent().getAgentId();
    }

    private String resolveModel() {
        String model = properties.getAgent().getModel();
        return model == null || model.isBlank() ? null : model;
    }

    /** 一轮 Agent 输出。字段只在 imExecutor 上访问，{@code handle} 例外（agent 线程写）。 */
    private static final class Turn {

        private final String conversationId;
        private final String msgId;
        private final String triggerMsgId;
        private final StringBuilder text = new StringBuilder();
        private long streamSeq;
        private boolean awaitingConfirmation;
        private boolean finished;
        private volatile AgentTurn handle;

        private Turn(String conversationId, String msgId, String triggerMsgId) {
            this.conversationId = conversationId;
            this.msgId = msgId;
            this.triggerMsgId = triggerMsgId;
        }
    }
}
