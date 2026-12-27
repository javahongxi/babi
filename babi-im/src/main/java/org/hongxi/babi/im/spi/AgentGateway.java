package org.hongxi.babi.im.spi;

/**
 * Agent 接入点（SPI）。
 *
 * <p>由 AI 侧（{@code babi-spring}）实现，IM 内核只定义接口：编译期与运行期都不依赖 AI，
 * AI 只是 IM 的一个可选接入方。缺失实现时 IM 退化为纯消息系统。
 *
 * <p><b>回调式而非响应式</b>：本接口刻意不使用 Reactor 类型，
 * {@code babi-im} 因此不引入 reactor-core 依赖。
 *
 * <p><b>线程约定</b>：{@link #start} / {@link #resume} 会在 IM 的 agent 线程上被调用
 * （不是 EventLoop、也不是 {@code imExecutor}），实现可以在调用线程上做同步准备；
 * 事件回调可能发生在实现内部的任意线程。
 */
public interface AgentGateway {

    /** 发起一轮 Agent 输出。 */
    AgentTurn start(AgentTurnRequest request, AgentEventListener listener);

    /** 恢复一轮被工具确认暂停的输出（同一轮内的续写）。 */
    AgentTurn resume(AgentResumeRequest request, AgentEventListener listener);
}
