package org.hongxi.babi.im.protocol;

/**
 * {@code TOOL_EVENT} 的事件类别。
 */
public enum ToolEventType {

    /** 工具被调用。 */
    TOOL_CALL,

    /** 工具执行结果。 */
    TOOL_RESULT,

    /** 工具需要人工确认（{@code requiresConfirmation} 暂停）。 */
    TOOL_CONFIRM,

    /** 子 agent 任务。 */
    SUBAGENT
}
