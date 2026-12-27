package org.hongxi.babi.im.message;

import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.protocol.MessageEvent;
import org.hongxi.babi.im.server.ImProperties;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * 内存版 {@link AckTracker}（一期单机实现）。
 *
 * <p>结构：{@code conn → conversationId → { ackSeq, pending: serverSeq → Pending }}。
 * 全部方法在单线程 {@code imExecutor} 上调用，无需并发控制。
 *
 * <p>{@code ackSeq} 只前进不后退；重传按指数退避（5s / 10s / 20s ...），
 * 次数耗尽后由调度侧 {@link #drop(PendingDelivery)} 放弃，交给客户端 {@code SYNC} 兜底。
 */
public class LocalAckTracker implements AckTracker {

    private final Map<Conn, Map<String, Progress>> byConn = new HashMap<>();
    private final long timeoutMs;

    public LocalAckTracker(ImProperties properties) {
        this.timeoutMs = Math.max(1L, properties.getAck().getTimeoutMs());
    }

    @Override
    public void track(Conn conn, MessageEvent event) {
        Progress progress = progress(conn, event.conversationId());
        progress.pending.putIfAbsent(event.serverSeq(),
                new Pending(event, System.currentTimeMillis() + timeoutMs));
    }

    @Override
    public void ack(Conn conn, String conversationId, long ackSeq) {
        Progress progress = progress(conn, conversationId);
        if (ackSeq > progress.ackSeq) {
            progress.ackSeq = ackSeq;
        }
        progress.pending.headMap(progress.ackSeq, true).clear();
    }

    @Override
    public void initAckSeq(Conn conn, String conversationId, long ackSeq) {
        progress(conn, conversationId).ackSeq = Math.max(0L, ackSeq);
    }

    @Override
    public long ackSeq(Conn conn, String conversationId) {
        Map<String, Progress> conversations = byConn.get(conn);
        if (conversations == null) {
            return 0L;
        }
        Progress progress = conversations.get(conversationId);
        return progress == null ? 0L : progress.ackSeq;
    }

    @Override
    public void release(Conn conn) {
        byConn.remove(conn);
    }

    @Override
    public List<PendingDelivery> dueRetries(long nowMillis) {
        List<PendingDelivery> due = new ArrayList<>();
        for (Map.Entry<Conn, Map<String, Progress>> entry : byConn.entrySet()) {
            for (Progress progress : entry.getValue().values()) {
                for (Pending pending : progress.pending.values()) {
                    if (pending.nextRetryAt <= nowMillis) {
                        due.add(new PendingDelivery(entry.getKey(), pending.event, pending.attempts));
                    }
                }
            }
        }
        return due;
    }

    @Override
    public void markRetried(PendingDelivery delivery, long nowMillis) {
        Pending pending = find(delivery);
        if (pending == null) {
            return;
        }
        pending.attempts = delivery.attempts() + 1;
        // 指数退避：首次重传后 2×，第二次 4× ...
        pending.nextRetryAt = nowMillis + timeoutMs * (1L << Math.min(pending.attempts, 16));
    }

    @Override
    public void drop(PendingDelivery delivery) {
        Progress progress = progress(delivery.conn(), delivery.event().conversationId());
        progress.pending.remove(delivery.event().serverSeq());
    }

    @Override
    public int pendingSize() {
        int total = 0;
        for (Map<String, Progress> conversations : byConn.values()) {
            for (Progress progress : conversations.values()) {
                total += progress.pending.size();
            }
        }
        return total;
    }

    private Pending find(PendingDelivery delivery) {
        Map<String, Progress> conversations = byConn.get(delivery.conn());
        if (conversations == null) {
            return null;
        }
        Progress progress = conversations.get(delivery.event().conversationId());
        return progress == null ? null : progress.pending.get(delivery.event().serverSeq());
    }

    private Progress progress(Conn conn, String conversationId) {
        return byConn.computeIfAbsent(conn, k -> new HashMap<>())
                .computeIfAbsent(conversationId, k -> new Progress());
    }

    /** 单个连接在单个会话上的投递进度。 */
    private static final class Progress {

        private long ackSeq;
        private final NavigableMap<Long, Pending> pending = new TreeMap<>();
    }

    /** 一条待确认下发。 */
    private static final class Pending {

        private final MessageEvent event;
        private int attempts;
        private long nextRetryAt;

        private Pending(MessageEvent event, long nextRetryAt) {
            this.event = event;
            this.nextRetryAt = nextRetryAt;
        }
    }
}
