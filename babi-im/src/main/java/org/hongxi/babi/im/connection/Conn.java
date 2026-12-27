package org.hongxi.babi.im.connection;

import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

/**
 * 一条已完成握手的客户端连接。
 *
 * <p>通过 Channel attribute 挂载，避免额外的反查 map。
 */
public final class Conn {

    private static final AttributeKey<Conn> ATTR = AttributeKey.valueOf("babi.im.conn");

    /** 连接状态。 */
    public enum State {
        /** 已建立连接，握手尚未完成。 */
        HANDSHAKING,
        /** 握手完成，可收发业务帧。 */
        READY,
        /** 正在关闭。 */
        CLOSING
    }

    private final String connId;
    private final String userId;
    private final String deviceId;
    private final Channel channel;
    private final long handshakeAt;
    private volatile State state;

    public Conn(String connId, String userId, String deviceId, Channel channel) {
        this.connId = connId;
        this.userId = userId;
        this.deviceId = deviceId;
        this.channel = channel;
        this.handshakeAt = System.currentTimeMillis();
        this.state = State.HANDSHAKING;
    }

    /** 把连接挂到 Channel attribute 上。 */
    public void attach() {
        channel.attr(ATTR).set(this);
    }

    /** 取 Channel 上挂载的连接；未握手时为 null。 */
    public static Conn of(Channel channel) {
        return channel.attr(ATTR).get();
    }

    public String connId() {
        return connId;
    }

    public String userId() {
        return userId;
    }

    public String deviceId() {
        return deviceId;
    }

    public Channel channel() {
        return channel;
    }

    public long handshakeAt() {
        return handshakeAt;
    }

    public State state() {
        return state;
    }

    public boolean isReady() {
        return state == State.READY;
    }

    public void markReady() {
        this.state = State.READY;
    }

    public void markClosing() {
        this.state = State.CLOSING;
    }

    @Override
    public String toString() {
        return "Conn{connId='" + connId + "', userId='" + userId + "', deviceId='" + deviceId + "'}";
    }
}
