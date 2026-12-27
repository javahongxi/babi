package org.hongxi.babi.im.handler;

import org.hongxi.babi.im.codec.ImFrame;
import org.hongxi.babi.im.connection.Conn;

/**
 * 单种帧类型的业务处理器。
 *
 * <p>实现类由装配层按 {@link org.hongxi.babi.im.codec.ImFrameType} 注册到
 * {@link ImDispatchHandler}；调用发生在单线程 {@code imExecutor} 上。
 */
public interface FrameHandler {

    /** 处理一帧（调用线程：imExecutor）。 */
    void handle(Conn conn, ImFrame frame);
}
