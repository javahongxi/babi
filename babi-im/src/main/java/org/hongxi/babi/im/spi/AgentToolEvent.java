package org.hongxi.babi.im.spi;

import org.hongxi.babi.im.protocol.ToolEventType;

/**
 * 一个工具事件（过程信息，瞬时）。
 *
 * @param type       事件类别
 * @param tool       工具名
 * @param state      执行状态（仅 {@code TOOL_RESULT}）
 * @param confirmKey 决策 key（仅 {@code TOOL_CONFIRM}）
 * @param toolInput  工具入参 JSON 字符串
 * @param agent      子 agent 展示名（仅 {@code SUBAGENT}）
 * @param task       子 agent 任务摘要（仅 {@code SUBAGENT}）
 */
public record AgentToolEvent(
        ToolEventType type,
        String tool,
        String state,
        String confirmKey,
        String toolInput,
        String agent,
        String task) {
}
