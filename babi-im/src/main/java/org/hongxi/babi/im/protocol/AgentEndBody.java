package org.hongxi.babi.im.protocol;

/**
 * {@code AGENT_END} 的帧体（瞬时帧）。
 *
 * <p>本帧只表示"过程结束"，**不是可靠投递**：完整内容由同 msgId 的
 * {@code MSG_PUSH}（{@code NEED_ACK}，seq 为 serverSeq）或后续 {@code SYNC} 承载。
 *
 * @param conversationId 会话 id
 * @param msgId          所属消息 id
 * @param status         结束状态
 * @param error          {@code ERROR} 时的原因
 */
public record AgentEndBody(
        String conversationId,
        String msgId,
        AgentEndStatus status,
        String error) {
}
