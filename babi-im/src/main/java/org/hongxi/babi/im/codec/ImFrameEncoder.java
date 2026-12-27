package org.hongxi.babi.im.codec;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageEncoder;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;

import java.util.List;

/**
 * {@link ImFrame} → {@code BinaryWebSocketFrame}。
 *
 * <p>必须放在 {@link ImFrameDecoder} 之后（更靠 tail）：outbound 事件从 tail
 * 向 head 传播，这样 {@code ImFrame} 才先被编码成 WebSocket 帧。
 */
public class ImFrameEncoder extends MessageToMessageEncoder<ImFrame> {

    @Override
    protected void encode(ChannelHandlerContext ctx, ImFrame msg, List<Object> out) {
        ByteBuf buf = ctx.alloc().buffer(ImFrameCodec.HEADER_BYTES + msg.body().length());
        ImFrameCodec.encode(msg, buf);
        out.add(new BinaryWebSocketFrame(buf));
    }
}
