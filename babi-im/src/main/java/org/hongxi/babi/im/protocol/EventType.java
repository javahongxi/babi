package org.hongxi.babi.im.protocol;

/**
 * 消息事件类型。
 *
 * <p>存储单元是事件而非消息快照：一期只产生 {@link #MSG_CREATED}，
 * 二期新增 {@link #MSG_EDITED} / {@link #MSG_REVOKED} 时存储格式不变，
 * 客户端按 {@code msgId} 把事件折叠成最终态。
 */
public enum EventType {

    MSG_CREATED,

    MSG_EDITED,

    MSG_REVOKED
}
