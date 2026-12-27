package org.hongxi.babi.im.codec;

/**
 * 一帧 IM 消息：16 字节定长头 + UTF-8 JSON body。
 *
 * @param type  帧类型
 * @param flags {@link ImFlags} 位组合
 * @param seq   语义随方向与类型变化（见方案 3.4）：可靠帧为 serverSeq / ackSeq，
 *              Agent 过程帧为 turn 内 streamSeq，心跳等瞬时帧为 0 或自增计数
 * @param body  UTF-8 JSON，可为空串
 */
public record ImFrame(ImFrameType type, int flags, long seq, String body) {

    public ImFrame {
        body = body == null ? "" : body;
    }

    /** 构造一个无 flag 的普通帧。 */
    public static ImFrame of(ImFrameType type, long seq, String body) {
        return new ImFrame(type, 0, seq, body);
    }

    /** 构造一个瞬时帧（心跳、在线状态等），不落库、不 ACK。 */
    public static ImFrame transientFrame(ImFrameType type, long seq) {
        return new ImFrame(type, ImFlags.TRANSIENT, seq, "");
    }

    public boolean needAck() {
        return (flags & ImFlags.NEED_ACK) != 0;
    }

    public boolean retransmit() {
        return (flags & ImFlags.RETRANSMIT) != 0;
    }

    public boolean isTransient() {
        return (flags & ImFlags.TRANSIENT) != 0;
    }
}
