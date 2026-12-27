package org.hongxi.babi.im.spi;

/**
 * 发起一轮 Agent 输出的请求。
 *
 * @param conversationId 会话 id，与 AI 侧的 sessionId 同一字符串空间
 * @param content        触发本轮的用户消息正文
 * @param senderId       触发者用户 id
 * @param triggerMsgId   触发本轮的用户消息 id（已落库，携带 serverSeq）
 * @param model          模型覆盖；为空表示用默认模型
 */
public record AgentTurnRequest(
        String conversationId,
        String content,
        String senderId,
        String triggerMsgId,
        String model) {
}
