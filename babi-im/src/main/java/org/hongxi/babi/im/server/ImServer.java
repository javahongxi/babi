package org.hongxi.babi.im.server;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.util.concurrent.DefaultThreadFactory;
import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.connection.ConnectionRegistry;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.protocol.GoAwayReason;
import org.hongxi.babi.im.store.MessageStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import java.util.concurrent.TimeUnit;

/**
 * IM 服务端：独立端口的 Netty WebSocket 服务。
 *
 * <p>使用独立的 {@link MultiThreadIoEventLoopGroup}（NIO），不与 Reactor Netty 共享
 * EventLoop（原生 Netty 无法复用 Reactor 的 {@code LoopResources}），代价是多一组线程，
 * 收益是 IM 内核与 AI 链路故障隔离。
 *
 * <p>作为 {@link SmartLifecycle} 随 Spring 上下文启停，phase 取最大值以先于
 * Web 服务器停止。
 */
public class ImServer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ImServer.class);

    private final ImProperties properties;
    private final ImChannelInitializer channelInitializer;
    private final ConnectionRegistry connectionRegistry;
    private final MessageStore messageStore;
    private final OutboundDispatcher dispatcher;

    private volatile boolean running;
    private EventLoopGroup bossGroup;
    private EventLoopGroup workerGroup;
    private Channel serverChannel;

    public ImServer(ImProperties properties, ImChannelInitializer channelInitializer,
            ConnectionRegistry connectionRegistry, MessageStore messageStore,
            OutboundDispatcher dispatcher) {
        this.properties = properties;
        this.channelInitializer = channelInitializer;
        this.connectionRegistry = connectionRegistry;
        this.messageStore = messageStore;
        this.dispatcher = dispatcher;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        bossGroup = new MultiThreadIoEventLoopGroup(1,
                new DefaultThreadFactory("babi-im-boss"), NioIoHandler.newFactory());
        // workerThreads = 0 时使用 Netty 默认线程数
        workerGroup = new MultiThreadIoEventLoopGroup(properties.getWorkerThreads(),
                new DefaultThreadFactory("babi-im-worker"), NioIoHandler.newFactory());
        try {
            ServerBootstrap bootstrap = new ServerBootstrap()
                    .group(bossGroup, workerGroup)
                    .channel(NioServerSocketChannel.class)
                    .option(ChannelOption.SO_BACKLOG, 128)
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childHandler(channelInitializer);
            serverChannel = bootstrap.bind(properties.getPort()).sync().channel();
            running = true;
            log.info("Babi IM listening on port {} path {}", properties.getPort(), properties.getPath());
        } catch (Exception e) {
            shutdownGroups();
            throw new IllegalStateException(
                    "Failed to start Babi IM server on port " + properties.getPort(), e);
        }
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        // 1. 通知所有在线连接
        for (Conn conn : connectionRegistry.all()) {
            dispatcher.goAway(conn, GoAwayReason.SHUTDOWN, "server is shutting down");
        }
        // 2. 关闭监听端口
        if (serverChannel != null) {
            serverChannel.close().syncUninterruptibly();
        }
        // 3. 刷盘：消息事件日志是唯一不变量，停机前落稳
        messageStore.flush();
        // 4. 关闭线程组
        shutdownGroups();
        log.info("Babi IM stopped");
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** phase 越大越先停止：保证 IM 早于 Web 服务器停机。 */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }

    private void shutdownGroups() {
        if (bossGroup != null) {
            bossGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS);
            bossGroup = null;
        }
        if (workerGroup != null) {
            workerGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS);
            workerGroup = null;
        }
        serverChannel = null;
    }
}
