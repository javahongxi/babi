package org.hongxi.babi.im.handler;

import org.hongxi.babi.im.agent.AgentTurnCoordinator;
import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.protocol.AgentInterruptBody;
import org.hongxi.babi.im.protocol.ErrorCode;
import org.hongxi.babi.im.protocol.ImJson;

/**
 * {@code AGENT_INTERRUPT} 处理：中断进行中的 Agent 输出。
 *
 * <p>已生成的内容仍会落库（保留半截回复），随后下发 {@code AGENT_END(INTERRUPTED)}。
 */
public class AgentInterruptHandler implements FrameHandler {

    private final AgentTurnCoordinator coordinator;
    private final OutboundDispatcher dispatcher;

    public AgentInterruptHandler(AgentTurnCoordinator coordinator, OutboundDispatcher dispatcher) {
        this.coordinator = coordinator;
        this.dispatcher = dispatcher;
    }

    @Override
    public void handle(Conn conn, ImFrame frame) {
        AgentInterruptBody body;
        try {
            body = ImJson.fromJson(frame.body(), AgentInterruptBody.class);
        } catch (IllegalArgumentException e) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "invalid AGENT_INTERRUPT body", frame.seq());
            return;
        }
        if (body == null || body.conversationId() == null || body.conversationId().isBlank()) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "conversationId is required", frame.seq());
            return;
        }
        coordinator.interrupt(body.conversationId());
    }
}
