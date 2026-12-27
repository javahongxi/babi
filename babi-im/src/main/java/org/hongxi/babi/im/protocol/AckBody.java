package org.hongxi.babi.im.protocol;

/**
 * {@code ACK} 帧的请求体。
 *
 * <p>帧头 {@code seq} 字段即 {@code ackSeq}：该连接在该会话已确认投递到的 serverSeq。
 *
 * <p><b>ACK 只表示投递确认，绝不等于"已读"</b>——已读是 per-user 的业务层序
 * （{@code readSeq}），一期不做。
 *
 * @param conversationId 被确认的会话
 */
public record AckBody(String conversationId) {
}
