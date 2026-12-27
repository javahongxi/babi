package org.hongxi.babi.im.handler;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.codec.ImFrameType;
import org.hongxi.babi.im.codec.ImProtocolException;
import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.protocol.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.Executor;

/**
 * pipeline 末端的帧分发器。
 *
 * <p>职责：校验连接已握手、按帧类型找到 {@link FrameHandler}、把业务处理投递到
 * 单线程 {@code imExecutor}（EventLoop 绝不阻塞），并统一处理 pipeline 异常。
 */
public class ImDispatchHandler extends ChannelInboundHandlerAdapter {

    private static final Logger log = LoggerFactory.getLogger(ImDispatchHandler.class);

    private final Map<ImFrameType, FrameHandler> handlers;
    private final Executor imExecutor;
    private final OutboundDispatcher dispatcher;

    public ImDispatchHandler(Map<ImFrameType, FrameHandler> handlers, Executor imExecutor,
            OutboundDispatcher dispatcher) {
        this.handlers = handlers;
        this.imExecutor = imExecutor;
        this.dispatcher = dispatcher;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (!(msg instanceof ImFrame frame)) {
            dispatcher.errorAndClose(ctx.channel(), ErrorCode.BAD_FRAME,
                    "only binary IM frames are supported", 0);
            return;
        }
        Conn conn = Conn.of(ctx.channel());
        if (conn == null || !conn.isReady()) {
            dispatcher.errorAndClose(ctx.channel(), ErrorCode.UNAUTHORIZED, "handshake required", frame.seq());
            return;
        }
        FrameHandler handler = handlers.get(frame.type());
        if (handler == null) {
            // 协议已定义但当前版本尚未实现的类型（二期的 READ / TYPING 等）
            dispatcher.error(ctx.channel(), ErrorCode.NOT_IMPLEMENTED,
                    "frame type not implemented: " + frame.type(), frame.seq());
            return;
        }
        imExecutor.execute(() -> {
            try {
                handler.handle(conn, frame);
            } catch (Exception e) {
                log.error("Failed to handle {} from {}: {}", frame.type(), conn, e.getMessage(), e);
                dispatcher.error(conn.channel(), ErrorCode.INTERNAL, "handler failure", frame.seq());
            }
        });
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        if (hasCause(cause, ImProtocolException.class)) {
            dispatcher.errorAndClose(ctx.channel(), ErrorCode.BAD_FRAME, cause.getMessage(), 0);
            return;
        }
        log.error("IM pipeline error on {}: {}", ctx.channel().remoteAddress(), cause.getMessage(), cause);
        dispatcher.errorAndClose(ctx.channel(), ErrorCode.INTERNAL, "internal error", 0);
    }

    private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        Throwable current = throwable;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
