package org.hongxi.babi.im.connection;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.codec.ImFrameType;
import org.hongxi.babi.im.codec.ImFlags;
import org.hongxi.babi.im.conversation.ConversationRegistry;
import org.hongxi.babi.im.message.AckTracker;
import org.hongxi.babi.im.message.OutboundDispatcher;
import org.hongxi.babi.im.protocol.ConversationState;
import org.hongxi.babi.im.protocol.ErrorCode;
import org.hongxi.babi.im.protocol.GoAwayReason;
import org.hongxi.babi.im.protocol.HandshakeAck;
import org.hongxi.babi.im.protocol.HandshakeRequest;
import org.hongxi.babi.im.protocol.ImJson;
import org.hongxi.babi.im.protocol.MessageEvent;
import org.hongxi.babi.im.protocol.PresenceBody;
import org.hongxi.babi.im.server.ImProperties;
import org.hongxi.babi.im.store.MessageStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 握手状态机：握手完成前只接受 {@code HANDSHAKE} 帧，完成后把业务帧交给下游分发。
 *
 * <p>握手处理投递到单线程 {@code imExecutor}，因此注册、订阅、顶替旧连接的
 * 顺序天然确定；{@code conn} 字段跨线程可见（EventLoop 读、imExecutor 写）。
 */
public class HandshakeHandler extends ChannelInboundHandlerAdapter {

    private static final Logger log = LoggerFactory.getLogger(HandshakeHandler.class);

    /** 一期默认会话，与 AI 侧默认 sessionId 同一字符串空间。 */
    private static final String DEFAULT_CONVERSATION = "default";

    private final ImProperties properties;
    private final Authenticator authenticator;
    private final ConnectionRegistry connectionRegistry;
    private final ConversationRegistry conversationRegistry;
    private final MessageStore messageStore;
    private final AckTracker ackTracker;
    private final OutboundDispatcher dispatcher;
    private final Executor imExecutor;

    private volatile Conn conn;
    private volatile ScheduledFuture<?> handshakeTimeout;

    public HandshakeHandler(ImProperties properties, Authenticator authenticator,
            ConnectionRegistry connectionRegistry, ConversationRegistry conversationRegistry,
            MessageStore messageStore, AckTracker ackTracker,
            OutboundDispatcher dispatcher, Executor imExecutor) {
        this.properties = properties;
        this.authenticator = authenticator;
        this.connectionRegistry = connectionRegistry;
        this.conversationRegistry = conversationRegistry;
        this.messageStore = messageStore;
        this.ackTracker = ackTracker;
        this.dispatcher = dispatcher;
        this.imExecutor = imExecutor;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        int timeoutSeconds = properties.getHandshakeTimeoutSeconds();
        if (timeoutSeconds <= 0) {
            return;
        }
        // 连接建立即开始计时：超时仍未完成握手直接关闭
        handshakeTimeout = ctx.executor().schedule(() -> {
            if (conn == null) {
                log.warn("Handshake timeout from {}", ctx.channel().remoteAddress());
                dispatcher.goAway(ctx.channel(), GoAwayReason.AUTH_FAILED, "handshake timeout");
            }
        }, timeoutSeconds, TimeUnit.SECONDS);
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (!(msg instanceof ImFrame frame)) {
            dispatcher.errorAndClose(ctx.channel(), ErrorCode.BAD_FRAME,
                    "only binary IM frames are supported", 0);
            return;
        }
        if (conn == null) {
            if (frame.type() != ImFrameType.HANDSHAKE) {
                dispatcher.errorAndClose(ctx.channel(), ErrorCode.UNAUTHORIZED, "handshake required", frame.seq());
                return;
            }
            imExecutor.execute(() -> handleHandshake(ctx, frame));
            return;
        }
        ctx.fireChannelRead(frame);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        cancelTimeout();
        Conn current = conn;
        if (current != null) {
            conn = null;
            current.markClosing();
            List<String> conversations = conversationRegistry.unsubscribeAll(current);
            connectionRegistry.unregister(current);
            log.info("Connection closed: {}", current);
            broadcastPresence(current, conversations, false);
            // AckTracker 不是线程安全的，清理必须回到 imExecutor
            try {
                imExecutor.execute(() -> ackTracker.release(current));
            } catch (RejectedExecutionException e) {
                log.debug("imExecutor already shut down, skip ack tracker release for {}", current);
            }
        }
        ctx.fireChannelInactive();
    }

    private void handleHandshake(ChannelHandlerContext ctx, ImFrame frame) {
        if (conn != null) {
            return; // 并发重复握手，忽略
        }
        HandshakeRequest request;
        try {
            request = ImJson.fromJson(frame.body(), HandshakeRequest.class);
        } catch (IllegalArgumentException e) {
            dispatcher.errorAndClose(ctx.channel(), ErrorCode.BAD_FRAME, "invalid handshake body", frame.seq());
            return;
        }
        AuthResult auth = authenticator.authenticate(request);
        if (auth == null) {
            log.warn("Handshake auth failed from {}", ctx.channel().remoteAddress());
            dispatcher.goAway(ctx.channel(), GoAwayReason.AUTH_FAILED, "authentication failed");
            return;
        }

        Conn newConn = new Conn("c-" + UUID.randomUUID(), auth.userId(), auth.deviceId(), ctx.channel());
        Conn replaced = connectionRegistry.register(newConn);
        if (replaced != null) {
            log.info("Duplicate login, kicking {} ({}/{})",
                    replaced.connId(), replaced.userId(), replaced.deviceId());
            dispatcher.goAway(replaced.channel(), GoAwayReason.DUPLICATE_LOGIN,
                    "replaced by a newer connection");
        }
        newConn.attach();

        List<HandshakeRequest.ConversationSubscription> subscriptions = resolveConversations(request);
        List<String> conversationIds = new ArrayList<>(subscriptions.size());
        for (HandshakeRequest.ConversationSubscription subscription : subscriptions) {
            conversationRegistry.subscribe(subscription.id(), newConn);
            conversationIds.add(subscription.id());
        }
        newConn.markReady();
        this.conn = newConn;
        cancelTimeout();

        List<ConversationState> states = new ArrayList<>(subscriptions.size());
        for (HandshakeRequest.ConversationSubscription subscription : subscriptions) {
            String conversationId = subscription.id();
            long maxSeq = messageStore.maxSeq(conversationId);
            long gapFrom = messageStore.gapFrom(conversationId);
            boolean needSync = maxSeq > subscription.lastAckSeq();
            states.add(new ConversationState(conversationId, maxSeq, gapFrom, needSync));
            ackTracker.initAckSeq(newConn, conversationId, subscription.lastAckSeq());
        }
        dispatcher.send(newConn, ImFrameType.HANDSHAKE_ACK, 0, 0L,
                new HandshakeAck(newConn.connId(), System.currentTimeMillis(), states));
        log.info("Handshake ok: {} conversations={}", newConn, conversationIds);

        // 缺口在内存窗口内 → 握手后直接补推；落在窗口外 → 客户端按 gapFrom 发起 SYNC
        for (int i = 0; i < subscriptions.size(); i++) {
            catchUp(newConn, subscriptions.get(i).lastAckSeq(), states.get(i));
        }

        broadcastPresence(newConn, conversationIds, true);
    }

    /** 握手后的窗口内补推：逐条重发 {@code MSG_PUSH}（带 {@code NEED_ACK}）并记 pending。 */
    private void catchUp(Conn conn, long lastAckSeq, ConversationState state) {
        if (!state.needSync()) {
            return;
        }
        if (lastAckSeq + 1 < state.gapFrom()) {
            log.info("Catch-up for {} conversation {} is outside the window (lastAckSeq={}, gapFrom={}), client must SYNC",
                    conn, state.id(), lastAckSeq, state.gapFrom());
            return;
        }
        List<MessageEvent> missed = messageStore.range(
                state.id(), lastAckSeq + 1, state.maxSeq(), properties.getStore().getWindowSize());
        for (MessageEvent event : missed) {
            ackTracker.track(conn, event);
            dispatcher.sendIfWritable(conn.channel(),
                    dispatcher.frame(ImFrameType.MSG_PUSH, ImFlags.NEED_ACK, event.serverSeq(), event));
        }
        log.info("Catch-up pushed {} events to {} for conversation {}", missed.size(), conn, state.id());
    }

    private static List<HandshakeRequest.ConversationSubscription> resolveConversations(HandshakeRequest request) {
        List<HandshakeRequest.ConversationSubscription> declared = request.conversations();
        if (declared == null || declared.isEmpty()) {
            return List.of(new HandshakeRequest.ConversationSubscription(DEFAULT_CONVERSATION, 0L));
        }
        List<String> ids = new ArrayList<>(declared.size());
        List<HandshakeRequest.ConversationSubscription> subscriptions = new ArrayList<>(declared.size());
        for (HandshakeRequest.ConversationSubscription subscription : declared) {
            if (subscription == null || subscription.id() == null || subscription.id().isBlank()) {
                continue;
            }
            if (!ids.contains(subscription.id())) {
                ids.add(subscription.id());
                subscriptions.add(new HandshakeRequest.ConversationSubscription(
                        subscription.id(), Math.max(0L, subscription.lastAckSeq())));
            }
        }
        return subscriptions.isEmpty()
                ? List.of(new HandshakeRequest.ConversationSubscription(DEFAULT_CONVERSATION, 0L))
                : List.copyOf(subscriptions);
    }

    private void broadcastPresence(Conn source, List<String> conversations, boolean online) {
        if (conversations.isEmpty()) {
            return;
        }
        PresenceBody body = new PresenceBody(source.userId(), source.deviceId(), online);
        for (String conversationId : conversations) {
            Collection<Conn> subscribers = conversationRegistry.subscribers(conversationId);
            List<Conn> targets = new ArrayList<>(subscribers.size());
            for (Conn subscriber : subscribers) {
                if (subscriber != source) {
                    targets.add(subscriber);
                }
            }
            dispatcher.broadcast(targets, ImFrameType.PRESENCE, ImFlags.TRANSIENT, 0L, body);
        }
    }

    private void cancelTimeout() {
        ScheduledFuture<?> timeout = handshakeTimeout;
        if (timeout != null) {
            timeout.cancel(false);
            handshakeTimeout = null;
        }
    }
}
