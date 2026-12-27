package org.hongxi.babi.im.message;

import io.netty.channel.Channel;
import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.codec.ImFrameType;
import org.hongxi.babi.im.codec.ImFlags;
import org.hongxi.babi.im.protocol.ImJson;
import org.hongxi.babi.im.server.ImProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 重传调度：周期扫描 {@link AckTracker} 的 pending 表，重发到期未确认的 {@code MSG_PUSH}。
 *
 * <p>扫描与重发都跑在单线程 {@code imExecutor} 上，因此与业务处理串行，无需加锁。
 * 一期 1 秒周期足够；吞吐上来后（M4）可换 {@code HashedWheelTimer}。
 *
 * <p>重传仍失败（次数耗尽）则放弃该条目——**消息落库是唯一不变量**，
 * 客户端凭 {@code lastAckSeq} 发起 {@code SYNC} 即可追平。
 */
public class AckRetryScheduler {

    private static final Logger log = LoggerFactory.getLogger(AckRetryScheduler.class);

    private final AckTracker ackTracker;
    private final OutboundDispatcher dispatcher;
    private final ScheduledExecutorService executor;
    private final long scanIntervalMs;
    private final int maxRetries;

    private volatile ScheduledFuture<?> future;

    public AckRetryScheduler(AckTracker ackTracker, OutboundDispatcher dispatcher,
            ScheduledExecutorService executor, ImProperties properties) {
        this.ackTracker = ackTracker;
        this.dispatcher = dispatcher;
        this.executor = executor;
        this.scanIntervalMs = Math.max(1L, properties.getAck().getScanIntervalMs());
        this.maxRetries = Math.max(0, properties.getAck().getMaxRetries());
    }

    public void start() {
        if (future != null) {
            return;
        }
        future = executor.scheduleWithFixedDelay(
                this::scan, scanIntervalMs, scanIntervalMs, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        ScheduledFuture<?> current = future;
        if (current != null) {
            current.cancel(false);
            future = null;
        }
    }

    private void scan() {
        try {
            long now = System.currentTimeMillis();
            List<PendingDelivery> due = ackTracker.dueRetries(now);
            for (PendingDelivery delivery : due) {
                if (delivery.attempts() >= maxRetries) {
                    ackTracker.drop(delivery);
                    log.debug("Giving up retransmission: conversation={} seq={} conn={}",
                            delivery.event().conversationId(), delivery.event().serverSeq(), delivery.conn());
                    continue;
                }
                Channel channel = delivery.conn().channel();
                if (!channel.isActive()) {
                    ackTracker.drop(delivery);
                    continue;
                }
                if (!channel.isWritable()) {
                    // 慢消费者：本次不重发，也不消耗重试次数，等下个周期
                    continue;
                }
                ImFrame frame = new ImFrame(ImFrameType.MSG_PUSH, ImFlags.NEED_ACK | ImFlags.RETRANSMIT,
                        delivery.event().serverSeq(), ImJson.toJson(delivery.event()));
                dispatcher.send(channel, frame);
                ackTracker.markRetried(delivery, now);
            }
        } catch (Exception e) {
            // 周期任务抛异常会被静默取消，必须兜住
            log.error("IM ack retry scan failed: {}", e.getMessage(), e);
        }
    }
}
