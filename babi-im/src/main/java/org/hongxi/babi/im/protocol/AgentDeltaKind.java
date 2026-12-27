package org.hongxi.babi.im.protocol;

/**
 * Agent 输出增量的类别。
 *
 * <p>只有 {@link #TEXT} 参与最终落库；{@link #REASONING} 是过程信息，
 * 只以瞬时帧下发，不进消息事件日志。
 */
public enum AgentDeltaKind {

    /** 正文增量。 */
    TEXT,

    /** 思考过程增量。 */
    REASONING
}
