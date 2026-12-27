package org.hongxi.babi.im.protocol;

/**
 * {@code AGENT_INTERRUPT} 的请求体（C→S）：中断进行中的 Agent 输出。
 *
 * <p>已生成的内容仍会落库（保留半截回复），随后下发 {@code AGENT_END(INTERRUPTED)}。
 *
 * @param conversationId 会话 id
 */
public record AgentInterruptBody(String conversationId) {
}
