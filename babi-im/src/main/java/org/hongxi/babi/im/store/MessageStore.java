package org.hongxi.babi.im.store;

import org.hongxi.babi.im.protocol.MessageEvent;

import java.util.List;
import java.util.Optional;

/**
 * 消息事件日志（SPI）。
 *
 * <p>存储单元是**事件**而非消息快照：一期只产生 {@code MSG_CREATED}，
 * 二期新增 {@code MSG_EDITED} / {@code MSG_REVOKED} 时本接口与文件格式都不变。
 *
 * <p><b>serverSeq 的唯一分配点在 {@link #append(MessageEvent)}</b>：seq 分配不得藏在
 * 静态字段或单例里，必须经本接口，跨进程时才能替换为分布式日志实现。
 *
 * <p>一期实现 {@link FileMessageStore} 在单线程 {@code imExecutor} 内调用，内部无并发。
 */
public interface MessageStore {

    /**
     * 分配 serverSeq 并落库。
     *
     * <p>幂等键 {@code (conversationId, clientMsgId)} 命中时不重复入库，
     * 直接返回已有事件（{@link AppendResult#duplicate()} 为 true，serverSeq 不变）。
     *
     * @param event 待入库事件，其 {@code serverSeq} 会被忽略并重新分配
     */
    AppendResult append(MessageEvent event);

    /** 该会话当前最大 serverSeq；无消息时为 0。 */
    long maxSeq(String conversationId);

    /**
     * 按 serverSeq 升序读取区间 {@code [fromSeq, toSeq]}。
     *
     * @param fromSeq 起始 seq（含），小于 1 时按 1 处理
     * @param toSeq   结束 seq（含）；小于等于 0 表示"到最新"
     * @param limit   最多返回条数
     */
    List<MessageEvent> range(String conversationId, long fromSeq, long toSeq, int limit);

    /** 幂等查重：仅覆盖内存窗口内的 {@code clientMsgId}。 */
    Optional<MessageEvent> findByClientMsgId(String conversationId, String clientMsgId);

    /** 内存窗口起点 seq；低于它的历史只能走 {@code SYNC} 落盘读取。 */
    long gapFrom(String conversationId);

    /** 刷盘（停机时调用）。 */
    void flush();
}
