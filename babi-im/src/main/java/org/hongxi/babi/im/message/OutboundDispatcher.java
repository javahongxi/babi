package org.hongxi.babi.im.message;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.codec.ImFrameType;
import org.hongxi.babi.im.connection.Conn;
import org.hongxi.babi.im.protocol.ErrorBody;
import org.hongxi.babi.im.protocol.ErrorCode;
import org.hongxi.babi.im.protocol.GoAwayBody;
import org.hongxi.babi.im.protocol.GoAwayReason;
import org.hongxi.babi.im.protocol.ImJson;

import java.util.Collection;

/**
 * 下行写出的唯一出口。
 *
 * <p>所有下行帧都必须经本类写出。{@code channel.writeAndFlush} 本身线程安全，
 * 但业务处理串行在单线程 {@code imExecutor} 上，因此同一 channel 的下行顺序
 * 天然确定——这从 M0 就位，避免 M2 的 token 增量乱序。
 *
 * <p>慢消费者保护：{@link #sendIfWritable(Channel, ImFrame)} 在 channel 不可写时
 * 不写出，由调用方只记账为 pending，交给重传周期或客户端 {@code SYNC} 兜底——
 * 服务端永不因某个慢连接阻塞或 OOM。
 */
public class OutboundDispatcher {

    /** 发送一个已构造好的帧。 */
    public void send(Channel channel, ImFrame frame) {
        channel.writeAndFlush(frame);
    }

    /** 构造一帧：body 只序列化一次，{@link ImFrame} 不可变，可对多个连接复用。 */
    public ImFrame frame(ImFrameType type, int flags, long seq, Object body) {
        return new ImFrame(type, flags, seq, ImJson.toJson(body));
    }

    /**
     * 仅在 channel 可写时写出。
     *
     * @return true 表示已写出；false 表示 channel 不可写，本次丢弃
     */
    public boolean sendIfWritable(Channel channel, ImFrame frame) {
        if (!channel.isWritable()) {
            return false;
        }
        channel.writeAndFlush(frame);
        return true;
    }

    /** 发送一帧，body 由对象序列化。 */
    public void send(Conn conn, ImFrameType type, int flags, long seq, Object body) {
        conn.channel().writeAndFlush(new ImFrame(type, flags, seq, ImJson.toJson(body)));
    }

    /** 向一组连接广播同一帧：body 只序列化一次，{@link ImFrame} 不可变可复用。 */
    public void broadcast(Collection<Conn> conns, ImFrameType type, int flags, long seq, Object body) {
        if (conns.isEmpty()) {
            return;
        }
        ImFrame frame = new ImFrame(type, flags, seq, ImJson.toJson(body));
        for (Conn conn : conns) {
            conn.channel().writeAndFlush(frame);
        }
    }

    /** 回 ERROR 帧，保持连接。 */
    public void error(Channel channel, ErrorCode code, String message, long refSeq) {
        channel.writeAndFlush(errorFrame(code, message, refSeq));
    }

    /** 回 ERROR 帧并关闭连接。 */
    public void errorAndClose(Channel channel, ErrorCode code, String message, long refSeq) {
        channel.writeAndFlush(errorFrame(code, message, refSeq)).addListener(ChannelFutureListener.CLOSE);
    }

    /** 发 GOAWAY 并关闭连接。 */
    public void goAway(Channel channel, GoAwayReason reason, String message) {
        ImFrame frame = new ImFrame(ImFrameType.GOAWAY, 0, 0L,
                ImJson.toJson(new GoAwayBody(reason, message)));
        channel.writeAndFlush(frame).addListener(ChannelFutureListener.CLOSE);
    }

    /** 发 GOAWAY 并关闭连接。 */
    public void goAway(Conn conn, GoAwayReason reason, String message) {
        goAway(conn.channel(), reason, message);
    }

    private static ImFrame errorFrame(ErrorCode code, String message, long refSeq) {
        return new ImFrame(ImFrameType.ERROR, 0, refSeq, ImJson.toJson(new ErrorBody(code, message, refSeq)));
    }
}
