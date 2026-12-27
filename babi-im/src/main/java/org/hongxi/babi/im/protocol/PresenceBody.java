package org.hongxi.babi.im.protocol;

/**
 * {@code PRESENCE} 瞬时帧的响应体：在线状态变更。
 *
 * <p>瞬时帧不落库、不占 serverSeq、不 ACK、丢失不补。
 *
 * @param userId   用户 id
 * @param deviceId 设备 id
 * @param online   是否在线
 */
public record PresenceBody(String userId, String deviceId, boolean online) {
}
