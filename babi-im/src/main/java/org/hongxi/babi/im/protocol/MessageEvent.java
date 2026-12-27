package org.hongxi.babi.im.protocol;

/**
 * 消息事件：IM 存储与投递的最小单元（不是消息快照）。
 *
 * @param serverSeq      会话内全序，由 {@code MessageStore.append} 分配，是存储与补齐的唯一依据
 * @param msgId          消息唯一 id（服务端生成）
 * @param conversationId 会话 id，与 AI 侧的 sessionId 同一字符串空间
 * @param eventType      事件类型
 * @param refMsgId       {@code MSG_EDITED} / {@code MSG_REVOKED} 指向原消息；{@code MSG_CREATED} 为 null
 * @param clientMsgId    幂等键（仅 {@code MSG_CREATED}）
 * @param senderId       发送者用户 id
 * @param origin         消息来源
 * @param content        正文
 * @param contentType    text / markdown / image / file ...
 * @param serverTime     服务端时间戳（毫秒）
 */
public record MessageEvent(
        long serverSeq,
        String msgId,
        String conversationId,
        EventType eventType,
        String refMsgId,
        String clientMsgId,
        String senderId,
        MessageOrigin origin,
        String content,
        String contentType,
        long serverTime) {
}
