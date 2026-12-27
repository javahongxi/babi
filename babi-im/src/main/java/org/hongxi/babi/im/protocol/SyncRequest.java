package org.hongxi.babi.im.protocol;

/**
 * {@code SYNC} 帧的请求体：请求补齐一段缺失的消息事件。
 *
 * <p>帧头 {@code seq} 字段为 {@code fromSeq}；本 body 里的 {@code fromSeq} 优先。
 *
 * @param conversationId 目标会话
 * @param fromSeq        起始 seq（含）；小于等于 0 时回退到帧头 seq
 * @param toSeq          结束 seq（含）；小于等于 0 表示"到最新"
 * @param limit          期望条数；服务端会裁剪到 {@code babi.im.store.sync-limit}
 */
public record SyncRequest(String conversationId, long fromSeq, long toSeq, int limit) {
}
