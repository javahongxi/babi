package org.hongxi.babi.im.protocol;

import java.util.List;

/**
 * {@code HANDSHAKE} 的请求体。
 *
 * @param userId        身份，一期默认 {@code local}；账号体系落地后由鉴权结果决定
 * @param deviceId      设备标识，同一用户可多端共存
 * @param token         鉴权 token；服务端配置为空时免鉴权
 * @param clientVersion 客户端版本，便于排查
 * @param conversations 声明订阅的会话；为空时服务端默认订阅 {@code default}
 */
public record HandshakeRequest(
        String userId,
        String deviceId,
        String token,
        String clientVersion,
        List<ConversationSubscription> conversations) {

    /** 握手时声明的会话订阅，以及客户端本地已确认到的位置。 */
    public record ConversationSubscription(String id, long lastAckSeq) {
    }
}
