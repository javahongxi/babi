package org.hongxi.babi.im.conversation;

import org.hongxi.babi.im.connection.Conn;

import java.util.Collection;
import java.util.List;

/**
 * 会话订阅表（SPI）。
 *
 * <p>语义严格限定为「谁在线订阅了这个会话」，**不是成员表**：成员关系是持久的，
 * 由后续的群管理提供；订阅是连接级的在线状态。一期不做成员校验。
 *
 * <p>跨进程时替换为分布式实现，广播必须经本抽象，不得直接遍历本地连接集合。
 */
public interface ConversationRegistry {

    /** 订阅会话。 */
    void subscribe(String conversationId, Conn conn);

    /** 取消订阅单个会话。 */
    void unsubscribe(String conversationId, Conn conn);

    /**
     * 取消该连接的全部订阅（连接断开时调用）。
     *
     * @return 被取消的会话 id
     */
    List<String> unsubscribeAll(Conn conn);

    /** 该会话当前的在线订阅者。 */
    Collection<Conn> subscribers(String conversationId);

    /** 该连接是否已订阅该会话。 */
    boolean isSubscribed(String conversationId, Conn conn);
}
