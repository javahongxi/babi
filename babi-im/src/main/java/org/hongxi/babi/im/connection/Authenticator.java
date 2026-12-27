package org.hongxi.babi.im.connection;

import org.hongxi.babi.im.protocol.HandshakeRequest;

/**
 * 握手鉴权（SPI）。
 *
 * <p>一期为静态 token；账号体系落地后替换为登录态校验实现，
 * 连接与消息模型不变。
 */
public interface Authenticator {

    /**
     * 校验握手请求。
     *
     * @return 认证通过的身份；校验失败返回 {@code null}
     */
    AuthResult authenticate(HandshakeRequest request);
}
