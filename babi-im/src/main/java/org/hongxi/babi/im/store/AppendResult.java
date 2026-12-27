package org.hongxi.babi.im.store;

import org.hongxi.babi.im.protocol.MessageEvent;

/**
 * {@link MessageStore#append(MessageEvent)} 的结果。
 *
 * @param event     落库后的事件，{@code serverSeq} 已分配
 * @param duplicate 是否命中幂等键（true 表示未新入库，回放已有事件）
 */
public record AppendResult(MessageEvent event, boolean duplicate) {
}
