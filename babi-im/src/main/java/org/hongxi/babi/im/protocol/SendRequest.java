package org.hongxi.babi.im.protocol;

/**
 * {@code MSG_SEND} 的请求体。
 *
 * @param conversationId 目标会话
 * @param clientMsgId    客户端生成的幂等键
 * @param content        正文
 * @param contentType    text / markdown ...
 */
public record SendRequest(
        String conversationId,
        String clientMsgId,
        String content,
        String contentType) {
}
