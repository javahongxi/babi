package org.hongxi.babi.im.protocol;

/**
 * {@code AGENT_BEGIN} 的帧体（瞬时帧）。
 *
 * <p>帧头 {@code seq} 为 turn 内 {@code streamSeq}（从 1 递增），不占 serverSeq。
 *
 * @param conversationId 会话 id
 * @param msgId          本轮 Agent 消息的 id；delta、{@code AGENT_END} 与最终落库的
 *                       {@code MessageEvent} 都用它，客户端按 msgId 折叠
 * @param agentId        Agent 身份（落库时的 {@code senderId}）
 * @param triggerMsgId   触发本轮的用户消息 id
 * @param resumed        是否为工具确认恢复后的续写段（同一 msgId 的第二段）
 */
public record AgentBeginBody(
        String conversationId,
        String msgId,
        String agentId,
        String triggerMsgId,
        boolean resumed) {
}
