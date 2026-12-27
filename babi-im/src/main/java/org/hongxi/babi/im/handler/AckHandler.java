package org.hongxi.babi.im.handler;

import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.message.AckTracker;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.protocol.AckBody;
import org.hongxi.babi.im.protocol.ErrorCode;
import org.hongxi.babi.im.protocol.ImJson;

/**
 * {@code ACK} 处理：投递确认。
 *
 * <p>帧头 {@code seq} 即 {@code ackSeq}，body 携带 {@code conversationId}。
 * 清除该连接在该会话 {@code pending} 中 ≤ ackSeq 的条目，{@code ackSeq} 只前进不后退。
 *
 * <p><b>ACK 只表示"投递确认"，不得当作已读</b>——已读是 per-user 的业务层序
 * （{@code readSeq}），一期不做。
 */
public class AckHandler implements FrameHandler {

    private final AckTracker ackTracker;
    private final OutboundDispatcher dispatcher;

    public AckHandler(AckTracker ackTracker, OutboundDispatcher dispatcher) {
        this.ackTracker = ackTracker;
        this.dispatcher = dispatcher;
    }

    @Override
    public void handle(Conn conn, ImFrame frame) {
        AckBody body;
        try {
            body = ImJson.fromJson(frame.body(), AckBody.class);
        } catch (IllegalArgumentException e) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "invalid ACK body", frame.seq());
            return;
        }
        if (body == null || body.conversationId() == null || body.conversationId().isBlank()) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "conversationId is required", frame.seq());
            return;
        }
        if (frame.seq() <= 0) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "ackSeq must be positive", frame.seq());
            return;
        }
        ackTracker.ack(conn, body.conversationId(), frame.seq());
    }
}
