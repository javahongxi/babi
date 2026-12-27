package org.hongxi.babi.im.protocol;

/**
 * {@code GOAWAY} 帧的响应体：服务端主动关闭连接。
 *
 * @param reason  关闭原因
 * @param message 可读说明
 */
public record GoAwayBody(GoAwayReason reason, String message) {
}
