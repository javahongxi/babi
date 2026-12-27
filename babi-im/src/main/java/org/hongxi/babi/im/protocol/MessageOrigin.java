package org.hongxi.babi.im.protocol;

/**
 * 消息来源类别。
 *
 * <p>一期恒为 {@link #USER}；M2 的 Agent 消息以 {@link #AGENT} 进入同一条
 * serverSeq 流，与用户消息共享同一套可靠投递机制。
 */
public enum MessageOrigin {

    USER,

    AGENT,

    SYSTEM
}
