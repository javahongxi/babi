package org.hongxi.babi.im.connection;

import org.hongxi.babi.im.protocol.HandshakeRequest;

/**
 * 静态 token 鉴权（一期实现）。
 *
 * <p>{@code babi.im.auth-token} 为空时免鉴权（本地单机默认），非空时强制校验。
 * 身份直接取握手请求里的 {@code userId} / {@code deviceId}，缺省为
 * {@code local} / {@code web}——一期不做账号体系，但身份从第一天就是一等公民。
 */
public class StaticTokenAuthenticator implements Authenticator {

    private static final String DEFAULT_USER_ID = "local";
    private static final String DEFAULT_DEVICE_ID = "web";

    private final String expectedToken;

    public StaticTokenAuthenticator(String expectedToken) {
        this.expectedToken = expectedToken == null ? "" : expectedToken;
    }

    @Override
    public AuthResult authenticate(HandshakeRequest request) {
        if (!expectedToken.isEmpty() && !expectedToken.equals(request.token())) {
            return null;
        }
        return new AuthResult(
                blankToDefault(request.userId(), DEFAULT_USER_ID),
                blankToDefault(request.deviceId(), DEFAULT_DEVICE_ID));
    }

    private static String blankToDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
