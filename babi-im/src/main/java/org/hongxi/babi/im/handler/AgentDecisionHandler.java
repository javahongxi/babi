package org.hongxi.babi.im.handler;

import org.hongxi.babi.im.agent.AgentTurnCoordinator;
import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.protocol.AgentDecisionBody;
import org.hongxi.babi.im.protocol.ErrorCode;
import org.hongxi.babi.im.protocol.ImJson;

/**
 * {@code AGENT_DECISION} 处理：恢复被工具确认暂停的一轮 Agent 输出。
 *
 * <p>决策 key 必须原样回传（{@code TOOL_CONFIRM} 事件里的 {@code confirmKey}）。
 */
public class AgentDecisionHandler implements FrameHandler {

    private final AgentTurnCoordinator coordinator;
    private final OutboundDispatcher dispatcher;

    public AgentDecisionHandler(AgentTurnCoordinator coordinator, OutboundDispatcher dispatcher) {
        this.coordinator = coordinator;
        this.dispatcher = dispatcher;
    }

    @Override
    public void handle(Conn conn, ImFrame frame) {
        AgentDecisionBody body;
        try {
            body = ImJson.fromJson(frame.body(), AgentDecisionBody.class);
        } catch (IllegalArgumentException e) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "invalid AGENT_DECISION body", frame.seq());
            return;
        }
        if (body == null || body.conversationId() == null || body.conversationId().isBlank()) {
            dispatcher.error(conn.channel(), ErrorCode.BAD_FRAME, "conversationId is required", frame.seq());
            return;
        }
        coordinator.decide(conn, body.conversationId(), body.decisions());
    }
}
