package org.hongxi.babi.im.protocol;

/**
 * {@code MSG_SEND_ACK} 的处理结果。
 */
public enum SendStatus {

    /** 新落库。 */
    ACCEPTED,

    /** 幂等回放：同一 clientMsgId 已处理过，serverSeq 不变。 */
    DUPLICATE,

    /** 校验失败，附 {@code reason}。 */
    REJECTED
}
