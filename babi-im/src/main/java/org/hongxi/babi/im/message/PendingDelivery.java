package org.hongxi.babi.im.message;

import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.protocol.MessageEvent;

/**
 * 一条到期待重传的待确认下发。
 *
 * @param conn     目标连接
 * @param event    待重发的事件
 * @param attempts 已重传次数（首次下发为 0）
 */
public record PendingDelivery(Conn conn, MessageEvent event, int attempts) {
}
