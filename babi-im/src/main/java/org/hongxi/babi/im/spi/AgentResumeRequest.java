package org.hongxi.babi.im.spi;

import org.hongxi.babi.im.protocol.ToolDecision;

import java.util.List;

/**
 * 恢复一轮被工具确认暂停的 Agent 输出的请求。
 *
 * @param conversationId 会话 id
 * @param decisions      每条待确认工具调用一个决策
 * @param model          模型覆盖；为空表示用默认模型
 */
public record AgentResumeRequest(String conversationId, List<ToolDecision> decisions, String model) {
}
