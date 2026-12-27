package org.hongxi.babi.im.spi;

import org.hongxi.babi.im.protocol.AgentDeltaKind;
import org.hongxi.babi.im.protocol.AgentEndStatus;

/**
 * 一轮 Agent 输出的事件回调。
 *
 * <p>实现方（AI 侧）负责把自身的流式输出翻译成这些回调；**回调可能发生在任意线程**
 * （Reactor 调度器线程），IM 侧必须自行切回 {@code imExecutor} 再落库或写帧。
 *
 * <p>回调语义：
 * <ul>
 * <li>{@link #onDelta} 可调用任意多次，文本增量按到达顺序拼接</li>
 * <li>{@link #onToolEvent} 可与 delta 交错</li>
 * <li>{@link #onEnd} 每段流**至多一次**；工具确认暂停时是 {@code AWAITING_CONFIRMATION}，
 *     恢复后以同一 msgId 重新开始新一段</li>
 * </ul>
 */
public interface AgentEventListener {

    /** 一段输出增量。 */
    void onDelta(AgentDeltaKind kind, String text);

    /** 一个工具事件（过程信息）。 */
    void onToolEvent(AgentToolEvent event);

    /** 一段输出结束。 */
    void onEnd(AgentEndStatus status, String error);
}
