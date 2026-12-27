package org.hongxi.babi.im.codec;

import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageDecoder;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;

import java.util.List;

/**
 * {@code BinaryWebSocketFrame} → {@link ImFrame}。
 *
 * <p>帧格式违规时抛 {@link ImProtocolException}，由 pipeline 末端的 handler
 * 统一回 {@code ERROR(BAD_FRAME)} 并关闭连接。
 *
 * <p>非 binary 的 WebSocket 帧（如 TextWebSocketFrame）不在本 handler 的
 * 匹配范围内，会继续向下传播，由业务 handler 拒绝。
 */
public class ImFrameDecoder extends MessageToMessageDecoder<BinaryWebSocketFrame> {

    @Override
    protected void decode(ChannelHandlerContext ctx, BinaryWebSocketFrame msg, List<Object> out) {
        out.add(ImFrameCodec.decode(msg.content()));
    }
}
