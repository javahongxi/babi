package org.hongxi.babi.im.server;

import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.timeout.IdleStateHandler;
import org.hongxi.babi.im.codec.ImFrameDecoder;
import org.hongxi.babi.im.codec.ImFrameEncoder;
import org.hongxi.babi.im.codec.ImFrameType;
import org.hongxi.babi.im.connection.Authenticator;
import org.hongxi.babi.im.connection.ConnectionRegistry;
import org.hongxi.babi.im.connection.HandshakeHandler;
import org.hongxi.babi.im.connection.HeartbeatHandler;
import org.hongxi.babi.im.conversation.ConversationRegistry;
import org.hongxi.babi.im.handler.FrameHandler;
import org.hongxi.babi.im.handler.ImDispatchHandler;
import org.hongxi.babi.im.message.AckTracker;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.store.MessageStore;

import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * IM 连接的 pipeline 装配。
 *
 * <pre>
 * [HTTP 升级阶段]
 *   HttpServerCodec
 *   HttpObjectAggregator(64 KiB)
 *   WebSocketServerProtocolHandler(path, maxFrameSize)
 * [WS 就绪后]
 *   ImFrameDecoder            BinaryWebSocketFrame → ImFrame
 *   ImFrameEncoder            ImFrame → BinaryWebSocketFrame
 *   IdleStateHandler(readerIdle = heartbeat-seconds)
 *   HeartbeatHandler          空闲 → PING；连续未响应 → close
 *   HandshakeHandler          握手状态机
 *   ImDispatchHandler         按类型分发到 imExecutor
 * </pre>
 *
 * <p>{@code ImFrameEncoder} 必须放在 {@code ImFrameDecoder} 之后（更靠 tail）：
 * outbound 事件从 tail 向 head 传播，这样 {@code ImFrame} 才先被编码。
 *
 * <p>M4 私有 TCP 协议在此之前插 {@code ProtocolDetectHandler}，编解码无需改动。
 */
public class ImChannelInitializer extends ChannelInitializer<SocketChannel> {

    private static final int MAX_HTTP_AGGREGATE_BYTES = 65536;

    /** 写出水位：超过高水位后 {@code channel.isWritable()} 转 false，可靠帧改为只记账不写。 */
    private static final int WRITE_BUFFER_LOW_WATERMARK = 16 * 1024;
    private static final int WRITE_BUFFER_HIGH_WATERMARK = 64 * 1024;

    private final ImProperties properties;
    private final Authenticator authenticator;
    private final ConnectionRegistry connectionRegistry;
    private final ConversationRegistry conversationRegistry;
    private final MessageStore messageStore;
    private final AckTracker ackTracker;
    private final OutboundDispatcher dispatcher;
    private final Map<ImFrameType, FrameHandler> handlers;
    private final Executor imExecutor;

    public ImChannelInitializer(ImProperties properties, Authenticator authenticator,
            ConnectionRegistry connectionRegistry, ConversationRegistry conversationRegistry,
            MessageStore messageStore, AckTracker ackTracker,
            OutboundDispatcher dispatcher, Map<ImFrameType, FrameHandler> handlers, Executor imExecutor) {
        this.properties = properties;
        this.authenticator = authenticator;
        this.connectionRegistry = connectionRegistry;
        this.conversationRegistry = conversationRegistry;
        this.messageStore = messageStore;
        this.ackTracker = ackTracker;
        this.dispatcher = dispatcher;
        this.handlers = handlers;
        this.imExecutor = imExecutor;
    }

    @Override
    protected void initChannel(SocketChannel channel) {
        ChannelPipeline pipeline = channel.pipeline();
        channel.config().setWriteBufferWaterMark(
                new WriteBufferWaterMark(WRITE_BUFFER_LOW_WATERMARK, WRITE_BUFFER_HIGH_WATERMARK));

        // HTTP 升级阶段
        pipeline.addLast(new HttpServerCodec());
        pipeline.addLast(new HttpObjectAggregator(MAX_HTTP_AGGREGATE_BYTES));
        pipeline.addLast(new WebSocketServerProtocolHandler(
                properties.getPath(), null, true, properties.getMaxFrameBytes()));

        // WS 就绪后
        pipeline.addLast(new ImFrameDecoder());
        pipeline.addLast(new ImFrameEncoder());
        pipeline.addLast(new IdleStateHandler(properties.getHeartbeatSeconds(), 0, 0, TimeUnit.SECONDS));
        pipeline.addLast(new HeartbeatHandler(dispatcher, properties));
        pipeline.addLast(new HandshakeHandler(properties, authenticator, connectionRegistry,
                conversationRegistry, messageStore, ackTracker, dispatcher, imExecutor));
        pipeline.addLast(new ImDispatchHandler(handlers, imExecutor, dispatcher));
    }
}
