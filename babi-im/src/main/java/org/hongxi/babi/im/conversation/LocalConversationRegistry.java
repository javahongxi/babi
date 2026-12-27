package org.hongxi.babi.im.conversation;

import org.hongxi.babi.im.connection.Conn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存版 {@link ConversationRegistry}（一期单机实现）。
 *
 * <p>双向索引：{@code conversationId → Set<Conn>} 与 {@code Conn → Set<conversationId>}，
 * 后者用于连接断开时一次性退订。
 */
public class LocalConversationRegistry implements ConversationRegistry {

    private final Map<String, Set<Conn>> byConversation = new ConcurrentHashMap<>();
    private final Map<Conn, Set<String>> byConn = new ConcurrentHashMap<>();

    @Override
    public void subscribe(String conversationId, Conn conn) {
        byConversation.computeIfAbsent(conversationId, k -> ConcurrentHashMap.newKeySet()).add(conn);
        byConn.computeIfAbsent(conn, k -> ConcurrentHashMap.newKeySet()).add(conversationId);
    }

    @Override
    public void unsubscribe(String conversationId, Conn conn) {
        Set<Conn> conns = byConversation.get(conversationId);
        if (conns != null) {
            conns.remove(conn);
            if (conns.isEmpty()) {
                byConversation.remove(conversationId, conns);
            }
        }
        Set<String> conversations = byConn.get(conn);
        if (conversations != null) {
            conversations.remove(conversationId);
            if (conversations.isEmpty()) {
                byConn.remove(conn, conversations);
            }
        }
    }

    @Override
    public List<String> unsubscribeAll(Conn conn) {
        Set<String> conversations = byConn.remove(conn);
        if (conversations == null || conversations.isEmpty()) {
            return List.of();
        }
        List<String> removed = new ArrayList<>(conversations.size());
        for (String conversationId : conversations) {
            Set<Conn> conns = byConversation.get(conversationId);
            if (conns != null) {
                conns.remove(conn);
                if (conns.isEmpty()) {
                    byConversation.remove(conversationId, conns);
                }
            }
            removed.add(conversationId);
        }
        return List.copyOf(removed);
    }

    @Override
    public Collection<Conn> subscribers(String conversationId) {
        Set<Conn> conns = byConversation.get(conversationId);
        return conns == null ? List.of() : List.copyOf(conns);
    }

    @Override
    public boolean isSubscribed(String conversationId, Conn conn) {
        Set<Conn> conns = byConversation.get(conversationId);
        return conns != null && conns.contains(conn);
    }
}
