package org.hongxi.babi.im.handler;

import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.codec.ImFrameType;
import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.conversation.ConversationRegistry;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.protocol.ErrorCode;
import org.hongxi.babi.im.protocol.ImJson;
import org.hongxi.babi.im.protocol.MessageEvent;
import org.hongxi.babi.im.protocol.SyncRequest;
import org.hongxi.babi.im.protocol.SyncResponse;
import org.hongxi.babi.im.store.MessageStore;

import java.util.List;

/**
 * {@code SYNC} 处理：断线补齐。
 *
 * <p>从 {@link MessageStore} 按 serverSeq 升序读取区间并回 {@code SYNC_RESP}：
 * 窗口内走内存，窗口外顺序读文件。{@code hasMore=true} 时客户端应继续请求
 * {@code lastSeq + 1}，直到追平。
 *
 * <p>{@code SYNC_RESP} 本身**不带** {@code NEED_ACK}：补齐可由客户端随时重发，
 * 客户端按 {@code serverSeq} 幂等丢弃。不丢、不重、不乱序由三点保证：
 * serverSeq 单调连续、SYNC 按序返回、客户端按 seq 幂等。
 */
public class SyncHandler implements FrameHandler {

    private final ConversationRegistry conversationRegistry;
    private final MessageStore messageStore;
    private final OutboundDispatcher dispatcher;
    private final int syncLimit;

    public SyncHandler(ConversationRegistry conversationRegistry, MessageStore messageStore,
            OutboundDispatcher dispatcher, int syncLimit) {
        this.conversationRegistry = conversationRegistry;
        this.messageStore = messageStore;
        this.dispatcher = dispatcher;
        this.syncLimit = Math.max(1, syncLimit);
    }

    @Override
    public void handle(Conn conn, ImFrame frame) {
        SyncRequest request;
        try {
            request = ImJson.fromJson(frame.body(), SyncRequest.class);
        } catch (IllegalArgumentException e) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "invalid SYNC body", frame.seq());
            return;
        }
        if (request == null || request.conversationId() == null || request.conversationId().isBlank()) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "conversationId is required", frame.seq());
            return;
        }
        String conversationId = request.conversationId();
        if (!conversationRegistry.isSubscribed(conversationId, conn)) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME,
                    "not subscribed to conversation: " + conversationId, frame.seq());
            return;
        }

        long fromSeq = request.fromSeq() > 0 ? request.fromSeq() : frame.seq();
        if (fromSeq <= 0) {
            fromSeq = 1L;
        }
        long maxSeq = messageStore.maxSeq(conversationId);
        long toSeq = request.toSeq() > 0 ? Math.min(request.toSeq(), maxSeq) : maxSeq;
        int limit = request.limit() > 0 ? Math.min(request.limit(), syncLimit) : syncLimit;

        List<MessageEvent> events = toSeq >= fromSeq
                ? messageStore.range(conversationId, fromSeq, toSeq, limit)
                : List.of();
        long lastSeq = events.isEmpty() ? 0L : events.get(events.size() - 1).serverSeq();
        boolean hasMore = !events.isEmpty() && lastSeq < toSeq;

        dispatcher.send(conn, ImFrameType.SYNC_RESP, 0, lastSeq, new SyncResponse(
                conversationId, events, fromSeq, toSeq, hasMore, messageStore.gapFrom(conversationId)));
    }
}
