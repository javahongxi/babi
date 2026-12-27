package org.hongxi.babi.im.protocol;

/**
 * {@code GOAWAY} 帧的关闭原因。
 */
public enum GoAwayReason {

    /** 服务端优雅停机。 */
    SHUTDOWN,

    /** 同一 userId + deviceId 重复登录，旧连接被顶掉。 */
    DUPLICATE_LOGIN,

    /** 协议违规。 */
    PROTOCOL_ERROR,

    /** 鉴权失败或握手超时。 */
    AUTH_FAILED
}
