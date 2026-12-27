package org.hongxi.babi.im.protocol;

/**
 * 握手响应里单个会话的位置信息。
 *
 * @param id       会话 id
 * @param maxSeq   服务端当前最大 serverSeq
 * @param gapFrom  内存窗口起点 seq，低于它的历史需走 SYNC 落盘读取
 * @param needSync 客户端是否落后于服务端（{@code maxSeq > lastAckSeq}）
 */
public record ConversationState(
        String id,
        long maxSeq,
        long gapFrom,
        boolean needSync) {
}
