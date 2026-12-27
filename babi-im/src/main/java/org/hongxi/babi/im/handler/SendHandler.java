package org.hongxi.babi.im.handler;

import org.hongxi.babi.im.agent.AgentTurnCoordinator;
import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.codec.ImFrameType;
import org.hongxi.babi.im.codec.ImFlags;
import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.conversation.ConversationRegistry;
import org.hongxi.babi.im.message.AckTracker;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.protocol.ErrorCode;
import org.hongxi.babi.im.protocol.EventType;
import org.hongxi.babi.im.protocol.ImJson;
import org.hongxi.babi.im.protocol.MessageEvent;
import org.hongxi.babi.im.protocol.MessageOrigin;
import org.hongxi.babi.im.protocol.SendAck;
import org.hongxi.babi.im.protocol.SendRequest;
import org.hongxi.babi.im.protocol.SendStatus;
import org.hongxi.babi.im.store.AppendResult;
import org.hongxi.babi.im.store.MessageStore;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * {@code MSG_SEND} 处理：校验 → 幂等 → 分配 serverSeq 落库 → 回执 → 可靠广播。
 *
 * <p>设计支点：**消息落库是唯一不变量，{@code MSG_PUSH} 只是"尽力通知"**。
 * 消息一旦落库拿到 {@code serverSeq}，客户端无论断线多久都能通过 {@code SYNC} 补齐。
 *
 * <p>两个安全点：
 * <ul>
 * <li>{@code MSG_SEND_ACK} 丢失是安全的——客户端重发同一 {@code clientMsgId}，服务端幂等回放同一条 ACK</li>
 * <li>{@code MSG_PUSH} 丢失是安全的——客户端凭 {@code lastAckSeq} / {@code SYNC} 补齐</li>
 * </ul>
 *
 * <p>消息事件已按方案填齐 {@code origin} / {@code eventType} / {@code refMsgId}，
 * 为二期编辑、撤回与 M2 的 Agent 消息预留。
 *
 * <p>M2 起，落库并广播之后把消息交给 {@link AgentTurnCoordinator}：Agent 的回复与这条
 * 用户消息共享同一条 serverSeq 流。协调器未启用时这一步是空操作，IM 退化为纯消息系统。
 */
public class SendHandler implements FrameHandler {

    private static final String DEFAULT_CONTENT_TYPE = "text";
    private static final Set<String> SUPPORTED_CONTENT_TYPES = Set.of("text", "markdown");

    private final ConversationRegistry conversationRegistry;
    private final OutboundDispatcher dispatcher;
    private final MessageStore messageStore;
    private final AckTracker ackTracker;
    private final AgentTurnCoordinator agentCoordinator;

    public SendHandler(ConversationRegistry conversationRegistry, OutboundDispatcher dispatcher,
            MessageStore messageStore, AckTracker ackTracker, AgentTurnCoordinator agentCoordinator) {
        this.conversationRegistry = conversationRegistry;
        this.dispatcher = dispatcher;
        this.messageStore = messageStore;
        this.ackTracker = ackTracker;
        this.agentCoordinator = agentCoordinator;
    }

    @Override
    public void handle(Conn conn, ImFrame frame) {
        SendRequest request;
        try {
            request = ImJson.fromJson(frame.body(), SendRequest.class);
        } catch (IllegalArgumentException e) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "invalid MSG_SEND body", frame.seq());
            return;
        }

        String rejectReason = validate(conn, request);
        if (rejectReason != null) {
            dispatcher.send(conn, ImFrameType.MSG_SEND_ACK, 0, frame.seq(), new SendAck(
                    request.conversationId(), request.clientMsgId(), 0L, null,
                    System.currentTimeMillis(), SendStatus.REJECTED, rejectReason));
            return;
        }

        String conversationId = request.conversationId();
        // 幂等查重：命中则回放原结果，不重复入库、不重复广播
        Optional<MessageEvent> existing = messageStore.findByClientMsgId(conversationId, request.clientMsgId());
        if (existing.isPresent()) {
            MessageEvent event = existing.get();
            dispatcher.send(conn, ImFrameType.MSG_SEND_ACK, 0, frame.seq(), new SendAck(
                    conversationId, request.clientMsgId(), event.serverSeq(), event.msgId(),
                    event.serverTime(), SendStatus.DUPLICATE, null));
            return;
        }

        MessageEvent draft = new MessageEvent(
                0L,
                "m-" + UUID.randomUUID(),
                conversationId,
                EventType.MSG_CREATED,
                null,
                request.clientMsgId(),
                conn.userId(),
                MessageOrigin.USER,
                request.content(),
                normalizeContentType(request.contentType()),
                System.currentTimeMillis());
        AppendResult result = messageStore.append(draft);
        MessageEvent event = result.event();

        // "已持久化"的唯一凭据：落库之后才回 ACK
        dispatcher.send(conn, ImFrameType.MSG_SEND_ACK, 0, frame.seq(), new SendAck(
                conversationId, request.clientMsgId(), event.serverSeq(), event.msgId(),
                event.serverTime(), result.duplicate() ? SendStatus.DUPLICATE : SendStatus.ACCEPTED, null));
        if (result.duplicate()) {
            return;
        }

        // 广播：发送方自己也会收到（多端一致性）
        ImFrame push = dispatcher.frame(ImFrameType.MSG_PUSH, ImFlags.NEED_ACK, event.serverSeq(), event);
        for (Conn subscriber : conversationRegistry.subscribers(conversationId)) {
            // 无论是否写出都要记账：不可写时只记账，由重传周期或 SYNC 兜底
            ackTracker.track(subscriber, event);
            dispatcher.sendIfWritable(subscriber.channel(), push);
        }

        // Agent 触发放在最后：Agent 回复的 serverSeq 必须排在这条用户消息之后
        agentCoordinator.onUserMessage(conversationId, event.content(), event.senderId(), event.msgId());
    }

    private String validate(Conn conn, SendRequest request) {
        if (request.conversationId() == null || request.conversationId().isBlank()) {
            return "conversationId is required";
        }
        if (!conversationRegistry.isSubscribed(request.conversationId(), conn)) {
            return "not subscribed to conversation: " + request.conversationId();
        }
        if (request.clientMsgId() == null || request.clientMsgId().isBlank()) {
            return "clientMsgId is required";
        }
        if (request.content() == null || request.content().isEmpty()) {
            return "content is empty";
        }
        String contentType = normalizeContentType(request.contentType());
        if (!SUPPORTED_CONTENT_TYPES.contains(contentType)) {
            return "unsupported contentType: " + contentType;
        }
        return null;
    }

    private static String normalizeContentType(String contentType) {
        return contentType == null || contentType.isBlank() ? DEFAULT_CONTENT_TYPE : contentType;
    }
}
