package org.hongxi.babi.im.connection;

/**
 * 鉴权通过后的连接身份。
 *
 * @param userId   用户 id
 * @param deviceId 设备 id
 */
public record AuthResult(String userId, String deviceId) {
}
