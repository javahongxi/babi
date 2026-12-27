package org.hongxi.babi.im.connection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存版 {@link ConnectionRegistry}（一期单机实现）。
 *
 * <p>索引结构：{@code userId → deviceId → Conn}。
 */
public class LocalConnectionRegistry implements ConnectionRegistry {

    private final Map<String, Map<String, Conn>> byUser = new ConcurrentHashMap<>();

    @Override
    public Conn register(Conn conn) {
        Conn old = byUser.computeIfAbsent(conn.userId(), k -> new ConcurrentHashMap<>())
                .put(conn.deviceId(), conn);
        return old == conn ? null : old;
    }

    @Override
    public void unregister(Conn conn) {
        Map<String, Conn> devices = byUser.get(conn.userId());
        if (devices == null) {
            return;
        }
        // 两参数 remove：仅当映射的仍是本连接时才移除，避免误删顶替者
        devices.remove(conn.deviceId(), conn);
        if (devices.isEmpty()) {
            byUser.remove(conn.userId(), devices);
        }
    }

    @Override
    public Conn find(String userId, String deviceId) {
        Map<String, Conn> devices = byUser.get(userId);
        return devices == null ? null : devices.get(deviceId);
    }

    @Override
    public Collection<Conn> online(String userId) {
        Map<String, Conn> devices = byUser.get(userId);
        return devices == null ? List.of() : List.copyOf(devices.values());
    }

    @Override
    public Collection<Conn> all() {
        List<Conn> conns = new ArrayList<>();
        for (Map<String, Conn> devices : byUser.values()) {
            conns.addAll(devices.values());
        }
        return List.copyOf(conns);
    }

    @Override
    public int size() {
        int total = 0;
        for (Map<String, Conn> devices : byUser.values()) {
            total += devices.size();
        }
        return total;
    }
}
