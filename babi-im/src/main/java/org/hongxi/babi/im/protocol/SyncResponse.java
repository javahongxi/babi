package org.hongxi.babi.im.protocol;

import java.util.List;

/**
 * {@code SYNC_RESP} 帧的响应体。
 *
 * <p>帧头 {@code seq} 为本批最后一条事件的 serverSeq（空批为 0）。
 *
 * @param conversationId 会话 id
 * @param events         补齐的事件，按 serverSeq 升序；客户端按 serverSeq 幂等丢弃
 * @param fromSeq        本批起始 seq
 * @param toSeq          本批目标结束 seq
 * @param hasMore        区间是否被 {@code limit} 截断；true 时客户端应继续请求 {@code lastSeq + 1}
 * @param gapFrom        内存窗口起点，低于它的历史需再次 SYNC 落盘读取
 */
public record SyncResponse(
        String conversationId,
        List<MessageEvent> events,
        long fromSeq,
        long toSeq,
        boolean hasMore,
        long gapFrom) {
}
