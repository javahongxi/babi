package org.hongxi.babi.im.server;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.netty.util.concurrent.DefaultThreadFactory;
import org.hongxi.babi.im.agent.AgentTurnCoordinator;
import org.hongxi.babi.im.codec.ImFrameType;
import org.hongxi.babi.im.connection.Authenticator;
import org.hongxi.babi.im.connection.ConnectionRegistry;
import org.hongxi.babi.im.connection.LocalConnectionRegistry;
import org.hongxi.babi.im.connection.StaticTokenAuthenticator;
import org.hongxi.babi.im.conversation.ConversationRegistry;
import org.hongxi.babi.im.conversation.LocalConversationRegistry;
import org.hongxi.babi.im.handler.AckHandler;
import org.hongxi.babi.im.handler.AgentDecisionHandler;
import org.hongxi.babi.im.handler.AgentInterruptHandler;
import org.hongxi.babi.im.handler.FrameHandler;
import org.hongxi.babi.im.handler.SendHandler;
import org.hongxi.babi.im.handler.SyncHandler;
import org.hongxi.babi.im.message.AckRetryScheduler;
import org.hongxi.babi.im.message.AckTracker;
import org.hongxi.babi.im.message.LocalAckTracker;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.spi.AgentGateway;
import org.hongxi.babi.im.store.FileMessageStore;
import org.hongxi.babi.im.store.MessageStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Babi IM 自动装配。
 *
 * <p>条件：{@code babi.im.enabled=true}（默认关闭，关闭时零影响）。
 *
 * <p>SPI 均标注 {@link ConditionalOnMissingBean}，可被外部实现覆盖；
 * 装配不引用 {@code babi-spring} 的任何 Bean，IM 内核可独立起进程。
 *
 * <p>Agent 接入（M2）是**可选**的：{@link AgentGateway} 由 AI 侧实现并注入，
 * 容器里没有该 Bean 时 {@link AgentTurnCoordinator} 持 null gateway，IM 退化为纯消息系统。
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "babi.im", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ImProperties.class)
public class ImAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public ConnectionRegistry connectionRegistry() {
        return new LocalConnectionRegistry();
    }

    @Bean
    @ConditionalOnMissingBean
    public ConversationRegistry conversationRegistry() {
        return new LocalConversationRegistry();
    }

    @Bean
    @ConditionalOnMissingBean
    public Authenticator authenticator(ImProperties properties) {
        return new StaticTokenAuthenticator(properties.getAuthToken());
    }

    @Bean
    public OutboundDispatcher outboundDispatcher() {
        return new OutboundDispatcher();
    }

    @Bean
    @ConditionalOnMissingBean
    public MessageStore messageStore(ImProperties properties) {
        return new FileMessageStore(properties);
    }

    @Bean
    @ConditionalOnMissingBean
    public AckTracker ackTracker(ImProperties properties) {
        return new LocalAckTracker(properties);
    }

    /**
     * 业务处理单线程：seq 分配、落库、广播全部串行，天然无锁且下行有序。
     *
     * <p>同时承担 ACK 重传扫描（周期任务与业务处理在同一线程，天然串行）。
     * 吞吐不够时（M4）按 conversationId 哈希分片，保持"同一会话单线程"不变。
     */
    @Bean(destroyMethod = "shutdown")
    public ScheduledExecutorService imExecutor() {
        return Executors.newSingleThreadScheduledExecutor(new DefaultThreadFactory("babi-im-exec"));
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    public AckRetryScheduler ackRetryScheduler(AckTracker ackTracker, OutboundDispatcher dispatcher,
            ScheduledExecutorService imExecutor, ImProperties properties) {
        return new AckRetryScheduler(ackTracker, dispatcher, imExecutor, properties);
    }

    /**
     * Agent 发起线程池：{@code gateway.start/resume} 在这里调用，与 {@code imExecutor} 隔离，
     * AI 侧的阻塞准备、ThreadLocal 与线程中断都不会污染 seq 分配与下行顺序。
     */
    @Bean(destroyMethod = "shutdown")
    public ExecutorService agentExecutor(ImProperties properties) {
        int threads = Math.max(1, properties.getAgent().getThreads());
        return Executors.newFixedThreadPool(threads, new DefaultThreadFactory("babi-im-agent"));
    }

    /**
     * Agent 轮次协调器；{@link AgentGateway} 缺失时为 null，Agent 接入整体静默。
     */
    @Bean
    public AgentTurnCoordinator agentTurnCoordinator(ObjectProvider<AgentGateway> gatewayProvider,
            ConversationRegistry conversationRegistry, MessageStore messageStore, AckTracker ackTracker,
            OutboundDispatcher dispatcher, ScheduledExecutorService imExecutor,
            ExecutorService agentExecutor, ImProperties properties) {
        return new AgentTurnCoordinator(gatewayProvider.getIfAvailable(), conversationRegistry,
                messageStore, ackTracker, dispatcher, imExecutor, agentExecutor, properties);
    }

    @Bean
    public SendHandler sendHandler(ConversationRegistry conversationRegistry, OutboundDispatcher dispatcher,
            MessageStore messageStore, AckTracker ackTracker, AgentTurnCoordinator agentTurnCoordinator) {
        return new SendHandler(conversationRegistry, dispatcher, messageStore, ackTracker, agentTurnCoordinator);
    }

    @Bean
    public AckHandler ackHandler(AckTracker ackTracker, OutboundDispatcher dispatcher) {
        return new AckHandler(ackTracker, dispatcher);
    }

    @Bean
    public SyncHandler syncHandler(ConversationRegistry conversationRegistry, MessageStore messageStore,
            OutboundDispatcher dispatcher, ImProperties properties) {
        return new SyncHandler(conversationRegistry, messageStore, dispatcher,
                properties.getStore().getSyncLimit());
    }

    @Bean
    public AgentDecisionHandler agentDecisionHandler(AgentTurnCoordinator agentTurnCoordinator,
            OutboundDispatcher dispatcher) {
        return new AgentDecisionHandler(agentTurnCoordinator, dispatcher);
    }

    @Bean
    public AgentInterruptHandler agentInterruptHandler(AgentTurnCoordinator agentTurnCoordinator,
            OutboundDispatcher dispatcher) {
        return new AgentInterruptHandler(agentTurnCoordinator, dispatcher);
    }

    /** 帧类型 → 处理器映射；二期追加 READ / TYPING 等处理器即可。 */
    @Bean
    public Map<ImFrameType, FrameHandler> imFrameHandlers(SendHandler sendHandler, AckHandler ackHandler,
            SyncHandler syncHandler, AgentDecisionHandler agentDecisionHandler,
            AgentInterruptHandler agentInterruptHandler) {
        Map<ImFrameType, FrameHandler> handlers = new EnumMap<>(ImFrameType.class);
        handlers.put(ImFrameType.MSG_SEND, sendHandler);
        handlers.put(ImFrameType.ACK, ackHandler);
        handlers.put(ImFrameType.SYNC, syncHandler);
        handlers.put(ImFrameType.AGENT_DECISION, agentDecisionHandler);
        handlers.put(ImFrameType.AGENT_INTERRUPT, agentInterruptHandler);
        return Collections.unmodifiableMap(handlers);
    }

    @Bean
    public ImChannelInitializer imChannelInitializer(ImProperties properties, Authenticator authenticator,
            ConnectionRegistry connectionRegistry, ConversationRegistry conversationRegistry,
            MessageStore messageStore, AckTracker ackTracker, OutboundDispatcher dispatcher,
            Map<ImFrameType, FrameHandler> imFrameHandlers, ScheduledExecutorService imExecutor) {
        return new ImChannelInitializer(properties, authenticator, connectionRegistry,
                conversationRegistry, messageStore, ackTracker, dispatcher, imFrameHandlers, imExecutor);
    }

    @Bean
    public ImServer imServer(ImProperties properties, ImChannelInitializer channelInitializer,
            ConnectionRegistry connectionRegistry, MessageStore messageStore,
            OutboundDispatcher dispatcher) {
        return new ImServer(properties, channelInitializer, connectionRegistry, messageStore, dispatcher);
    }

    /** 指标：仅在 classpath 上有 micrometer 时注册。 */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class ImMetricsConfiguration {

        @Bean
        public MeterBinder imMeterBinder(ConnectionRegistry connectionRegistry, AckTracker ackTracker) {
            return binder -> {
                Gauge.builder("babi.im.connections", connectionRegistry, ConnectionRegistry::size)
                        .description("Active Babi IM connections")
                        .register(binder);
                Gauge.builder("babi.im.pending", ackTracker, AckTracker::pendingSize)
                        .description("Unacknowledged IM deliveries pending retransmission")
                        .register(binder);
            };
        }
    }
}
