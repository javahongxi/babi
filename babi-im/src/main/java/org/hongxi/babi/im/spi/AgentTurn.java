package org.hongxi.babi.im.spi;

/**
 * 一轮 Agent 输出的句柄。
 */
@FunctionalInterface
public interface AgentTurn {

    /**
     * 取消本轮输出（尽力而为）。
     *
     * <p>实现应尽快返回、不得阻塞调用线程（IM 侧在 {@code imExecutor} 上调用）。
     * 取消后实现**不应**再回调 {@code onEnd}，收尾由 IM 侧负责。
     */
    void cancel();
}
