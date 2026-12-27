package org.hongxi.babi.im.protocol;

/**
 * {@code AGENT_DELTA} 的帧体（瞬时帧）。
 *
 * <p>帧头 {@code seq} 为 turn 内 {@code streamSeq}，客户端据此发现增量空洞。
 * 增量丢失**不影响一致性**：最终 {@code MSG_PUSH} 携带完整内容。
 *
 * @param conversationId 会话 id
 * @param msgId          所属消息 id
 * @param kind           增量类别
 * @param delta          增量文本
 */
public record AgentDeltaBody(
        String conversationId,
        String msgId,
        AgentDeltaKind kind,
        String delta) {
}
