package org.hongxi.babi.im.protocol;

/**
 * 一条工具确认决策（C→S {@code AGENT_DECISION} 的元素）。
 *
 * @param id      决策 key，即 {@code TOOL_CONFIRM} 事件里的 {@code confirmKey}，原样回传
 * @param allowed 是否允许执行
 * @param message 拒绝时给模型的说明
 */
public record ToolDecision(String id, boolean allowed, String message) {
}
