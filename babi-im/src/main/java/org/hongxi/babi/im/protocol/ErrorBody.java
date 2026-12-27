package org.hongxi.babi.im.protocol;

/**
 * {@code ERROR} 帧的响应体。
 *
 * @param code    错误码
 * @param message 可读说明
 * @param refSeq  出错帧的 seq；无法确定时为 0
 */
public record ErrorBody(ErrorCode code, String message, long refSeq) {
}
