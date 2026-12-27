package org.hongxi.babi.im.message;

import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.protocol.MessageEvent;

import java.util.List;

/**
 * 投递确认与重传记账（SPI）。
 *
 * <p>维护 {@code conn → conversationId → { ackSeq, pending }}。
 * {@code ackSeq} 是**传输层**的投递确认位置，与业务层的已读位置（{@code readSeq}）
 * 严格分离：ACK 帧只能表示投递确认。
 *
 * <p>全部方法在单线程 {@code imExecutor} 上调用，实现内部无需并发控制。
 */
public interface AckTracker {

    /**
     * 记一条待确认的下发。
     *
     * <p>无论帧是否真的写出都要记账：channel 不可写时只记账不写，
     * 由重传周期或客户端 {@code SYNC} 兜底。
     */
    void track(Conn conn, MessageEvent event);

    /** 收到 ACK：清除 {@code pending} 中 ≤ ackSeq 的条目，{@code ackSeq} 只前进不后退。 */
    void ack(Conn conn, String conversationId, long ackSeq);

    /** 握手时用客户端声明的 {@code lastAckSeq} 初始化该连接的确认位置。 */
    void initAckSeq(Conn conn, String conversationId, long ackSeq);

    /** 该连接在该会话已确认到的 serverSeq；无记录时为 0。 */
    long ackSeq(Conn conn, String conversationId);

    /** 连接断开：清理该连接的全部 pending（重连后由 {@code lastAckSeq} 重新计算缺口）。 */
    void release(Conn conn);

    /** 取所有已到重传时间的待确认条目。 */
    List<PendingDelivery> dueRetries(long nowMillis);

    /** 记一次重传：重传次数 +1，并按指数退避推迟下次重传时间。 */
    void markRetried(PendingDelivery delivery, long nowMillis);

    /** 放弃一条待确认条目（重传次数耗尽），不再重传，交给客户端 {@code SYNC} 兜底。 */
    void drop(PendingDelivery delivery);

    /** 当前待确认条目总数。 */
    int pendingSize();
}
