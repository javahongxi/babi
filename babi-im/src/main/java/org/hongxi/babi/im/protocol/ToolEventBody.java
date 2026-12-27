package org.hongxi.babi.im.protocol;

/**
 * {@code TOOL_EVENT} 的帧体（瞬时帧）。
 *
 * <p>工具事件是过程信息：不落库、不 ACK、丢失不补。
 *
 * @param conversationId 会话 id
 * @param msgId          所属 Agent 消息 id
 * @param type           事件类别
 * @param tool           工具名
 * @param state          执行状态（仅 {@code TOOL_RESULT}）
 * @param confirmKey     决策 key（仅 {@code TOOL_CONFIRM}），回传时原样使用
 * @param toolInput      工具入参 JSON 字符串
 * @param agent          子 agent 展示名（仅 {@code SUBAGENT}）
 * @param task           子 agent 任务摘要（仅 {@code SUBAGENT}）
 */
public record ToolEventBody(
        String conversationId,
        String msgId,
        ToolEventType type,
        String tool,
        String state,
        String confirmKey,
        String toolInput,
        String agent,
        String task) {
}
