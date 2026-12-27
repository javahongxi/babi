package org.hongxi.babi.im.protocol;

import java.util.List;

/**
 * {@code HANDSHAKE_ACK} 的响应体。
 *
 * @param connId        服务端分配的连接 id
 * @param serverTime    服务端时间戳（毫秒），供客户端校正时钟偏差
 * @param conversations 各订阅会话的位置信息
 */
public record HandshakeAck(
        String connId,
        long serverTime,
        List<ConversationState> conversations) {
}
