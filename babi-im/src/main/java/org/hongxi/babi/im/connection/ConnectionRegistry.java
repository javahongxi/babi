package org.hongxi.babi.im.connection;

import java.util.Collection;

/**
 * 连接注册表（SPI）。
 *
 * <p>语义是「在线连接」，不是成员表：同一 {@code userId} 可以有多个
 * {@code deviceId} 同时在线。跨进程时替换为 Redis / broker 实现，
 * 一期实现不得假设"一个用户只在一个进程"。
 */
public interface ConnectionRegistry {

    /**
     * 注册一条连接。
     *
     * @return 被顶替的同 {@code userId + deviceId} 旧连接；没有则返回 null
     */
    Conn register(Conn conn);

    /** 注销连接；只移除自身，不会误删顶替者。 */
    void unregister(Conn conn);

    /** 按 userId + deviceId 查找在线连接。 */
    Conn find(String userId, String deviceId);

    /** 该用户当前所有在线连接（多端）。 */
    Collection<Conn> online(String userId);

    /** 当前所有在线连接。 */
    Collection<Conn> all();

    /** 在线连接数。 */
    int size();
}
