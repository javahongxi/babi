package org.hongxi.babi.im.protocol;

import java.util.List;

/**
 * {@code AGENT_DECISION} 的请求体（C→S）：恢复被工具确认暂停的一轮 Agent 输出。
 *
 * @param conversationId 会话 id
 * @param decisions      每条待确认工具调用一个决策
 */
public record AgentDecisionBody(String conversationId, List<ToolDecision> decisions) {
}
