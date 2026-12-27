package org.hongxi.babi.im.protocol;

/**
 * {@code AGENT_END} 的结束状态。
 */
public enum AgentEndStatus {

    /** 正常结束，完整内容已落库并以 {@code MSG_PUSH} 可靠下发。 */
    COMPLETED,

    /** 被 {@code AGENT_INTERRUPT} 中断；已生成的内容仍会落库。 */
    INTERRUPTED,

    /** 出错；已生成的内容仍会落库，{@code error} 携带原因。 */
    ERROR,

    /**
     * 因工具确认（{@code requiresConfirmation}）暂停。
     *
     * <p>本段不落库、不结束整轮：客户端回 {@code AGENT_DECISION} 后服务端以
     * <b>同一 msgId</b> 重新 {@code AGENT_BEGIN} 继续，暂停前后的文本拼成一条消息。
     */
    AWAITING_CONFIRMATION
}
