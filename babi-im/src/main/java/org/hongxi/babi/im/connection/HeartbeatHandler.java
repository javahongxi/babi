package org.hongxi.babi.im.connection;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.timeout.IdleState;
import io.netty.handler.timeout.IdleStateEvent;
import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.codec.ImFrameType;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.server.ImProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 心跳保活。
 *
 * <p>读空闲达到 {@code babi.im.heartbeat-seconds} 时向客户端发 {@code PING}；
 * 连续 {@code babi.im.max-missed-pings} 次无响应则判定连接死亡并关闭。
 * 任何入站业务帧都算活跃，会清零未响应计数。
 *
 * <p>心跳是瞬时帧：不落库、不占 serverSeq、不 ACK、丢失不补。
 *
 * <p>本 handler 位于握手状态机之前，握手前的心跳同样生效，因此直接按 Channel
 * 发送而不依赖 {@link Conn}。
 */
public class HeartbeatHandler extends ChannelInboundHandlerAdapter {

    private static final Logger log = LoggerFactory.getLogger(HeartbeatHandler.class);

    private final OutboundDispatcher dispatcher;
    private final int maxMissedPings;

    /** 未响应计数与心跳序号：只在 EventLoop 线程访问，无需同步。 */
    private int missedPings;
    private long pingSeq;

    public HeartbeatHandler(OutboundDispatcher dispatcher, ImProperties properties) {
        this.dispatcher = dispatcher;
        this.maxMissedPings = properties.getMaxMissedPings();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (msg instanceof ImFrame frame) {
            if (frame.type() == ImFrameType.PONG) {
                missedPings = 0;
                return;
            }
            if (frame.type() == ImFrameType.PING) {
                // 客户端主动探测：回 PONG，seq 回显
                dispatcher.send(ctx.channel(), ImFrame.transientFrame(ImFrameType.PONG, frame.seq()));
                return;
            }
            missedPings = 0;
        }
        ctx.fireChannelRead(msg);
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt instanceof IdleStateEvent idle && idle.state() == IdleState.READER_IDLE) {
            if (++missedPings > maxMissedPings) {
                log.info("Heartbeat timeout, closing connection: {}", ctx.channel().remoteAddress());
                ctx.close();
                return;
            }
            dispatcher.send(ctx.channel(), ImFrame.transientFrame(ImFrameType.PING, ++pingSeq));
            return;
        }
        ctx.fireUserEventTriggered(evt);
    }
}
