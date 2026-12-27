package org.hongxi.babi.im.protocol;

/**
 * {@code MSG_SEND_ACK} 的响应体。
 *
 * <p>这是"消息已持久化"的唯一凭据。客户端未收到本帧时应重发同一
 * {@code clientMsgId}，服务端按幂等回放同一结果。
 *
 * @param conversationId 会话 id
 * @param clientMsgId    客户端幂等键
 * @param serverSeq      分配到的 serverSeq；幂等回放时与首次一致，{@code REJECTED} 时为 0
 * @param msgId          消息唯一 id
 * @param serverTime     服务端时间戳（毫秒）
 * @param status         处理结果
 * @param reason         {@code REJECTED} 时的原因
 */
public record SendAck(
        String conversationId,
        String clientMsgId,
        long serverSeq,
        String msgId,
        long serverTime,
        SendStatus status,
        String reason) {
}
