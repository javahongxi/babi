package org.hongxi.babi.im.codec;

import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;

/**
 * {@link ImFrame} 与字节流之间的静态编解码。
 *
 * <p>帧头布局（16 字节，大端）：
 * <pre>
 * magic(2) 0x42 0x41 ("BA") | version(1) 0x01 | type(1)
 * flags(1) | reserved(3) 填 0
 * seq(8)
 * body(UTF-8 JSON)
 * </pre>
 *
 * <p>帧本身**不含** body 长度字段：长度边界由传输适配层提供——WebSocket 用
 * binary frame 边界，M4 私有 TCP 模式用 {@code LengthFieldBasedFrameDecoder}。
 * 这样同一套编解码在两种传输下复用。
 */
public final class ImFrameCodec {

    /** 魔数 0x42 0x41（"BA"，Babi），写入时高位为 0x42、低位为 0x41。 */
    public static final int MAGIC = 0x4241;

    /** 帧格式版本，一期为 1。 */
    public static final int VERSION = 1;

    /** 定长头字节数。 */
    public static final int HEADER_BYTES = 16;

    private ImFrameCodec() {
    }

    /**
     * 从缓冲区解析一帧。
     *
     * @throws ImProtocolException 头部不合法或类型未知
     */
    public static ImFrame decode(ByteBuf in) {
        if (in.readableBytes() < HEADER_BYTES) {
            throw new ImProtocolException("frame too short: " + in.readableBytes() + " bytes");
        }
        int magic = in.readUnsignedShort();
        if (magic != MAGIC) {
            throw new ImProtocolException("bad magic: 0x" + Integer.toHexString(magic));
        }
        int version = in.readUnsignedByte();
        if (version != VERSION) {
            throw new ImProtocolException("unsupported frame version: " + version);
        }
        int typeCode = in.readUnsignedByte();
        int flags = in.readUnsignedByte();
        in.skipBytes(3); // reserved，接收方忽略
        long seq = in.readLong();

        ImFrameType type = ImFrameType.of(typeCode);
        if (type == ImFrameType.UNKNOWN) {
            throw new ImProtocolException("unknown frame type: 0x" + Integer.toHexString(typeCode));
        }
        int bodyBytes = in.readableBytes();
        String body = bodyBytes > 0
                ? in.readCharSequence(bodyBytes, StandardCharsets.UTF_8).toString()
                : "";
        return new ImFrame(type, flags, seq, body);
    }

    /** 把一帧写入缓冲区。 */
    public static void encode(ImFrame frame, ByteBuf out) {
        out.writeShort(MAGIC);
        out.writeByte(VERSION);
        out.writeByte(frame.type().code());
        out.writeByte(frame.flags());
        out.writeZero(3); // reserved
        out.writeLong(frame.seq());
        if (!frame.body().isEmpty()) {
            out.writeCharSequence(frame.body(), StandardCharsets.UTF_8);
        }
    }
}
