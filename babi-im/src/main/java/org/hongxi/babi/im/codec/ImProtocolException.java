package org.hongxi.babi.im.codec;

/**
 * 帧格式违规（magic / version / type / 长度不合法）。
 *
 * <p>由 pipeline 末端的 handler 捕获，统一回 {@code ERROR(BAD_FRAME)} 并关闭连接。
 */
public class ImProtocolException extends RuntimeException {

    public ImProtocolException(String message) {
        super(message);
    }
}
