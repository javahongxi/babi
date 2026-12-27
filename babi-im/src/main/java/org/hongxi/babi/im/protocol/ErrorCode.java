package org.hongxi.babi.im.protocol;

/**
 * {@code ERROR} 帧的错误码。
 */
public enum ErrorCode {

    /** 未握手就发送业务帧，或握手未完成。 */
    UNAUTHORIZED,

    /** 单帧超过 {@code babi.im.max-frame-bytes}。 */
    FRAME_TOO_LARGE,

    /** 帧格式违规（magic / version / 类型 / body 无法解析）。 */
    BAD_FRAME,

    /** 协议未定义的帧类型。 */
    UNKNOWN_TYPE,

    /** 协议已定义但当前版本尚未实现的帧类型（如 M0 阶段的 ACK / SYNC）。 */
    NOT_IMPLEMENTED,

    /** 触发限流。 */
    RATE_LIMITED,

    /** 服务端内部错误。 */
    INTERNAL
}
