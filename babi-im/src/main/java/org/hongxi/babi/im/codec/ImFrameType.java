package org.hongxi.babi.im.codec;

/**
 * IM 帧类型（16 字节帧头的 {@code type} 字段）。
 *
 * <p>只定义一期需要的类型。二期类型（{@code MSG_EVENT} / {@code READ} /
 * {@code TYPING} 等）按方案留号，新增枚举值不影响线格式兼容。
 *
 * <p>分段：{@code 0x01–0x0F} 连接 / 传输，{@code 0x10–0x1F} 消息，
 * {@code 0x20–0x2F} Agent（M2），{@code 0x30–0x3F} 账号 / 关系，
 * {@code 0x40–0x4F} 集群内部。
 *
 * <p>Agent 段的 S→C 帧全部是**瞬时帧**：它们承载过程（增量、工具事件），
 * 不占 serverSeq、不落库、不 ACK；Agent 的最终内容以 {@code MSG_PUSH} 可靠下发。
 */
public enum ImFrameType {

    // 0x01–0x0F 连接 / 传输
    HANDSHAKE(0x01),
    HANDSHAKE_ACK(0x02),
    PING(0x03),
    PONG(0x04),
    GOAWAY(0x05),
    /** 投递确认，seq 字段即 ackSeq（传输层，非已读）。 */
    ACK(0x06),
    /** 断线补齐请求，seq 字段为 fromSeq。 */
    SYNC(0x07),
    /** 断线补齐响应，seq 字段为本批最后一条的 serverSeq。 */
    SYNC_RESP(0x08),
    ERROR(0x09),

    // 0x10–0x1F 消息
    MSG_SEND(0x10),
    MSG_SEND_ACK(0x11),
    MSG_PUSH(0x12),
    /** 在线状态变更（瞬时帧）。0x13–0x16 为二期的 MSG_EVENT / READ / READ_NOTIFY / TYPING 留号。 */
    PRESENCE(0x17),

    // 0x20–0x2F Agent（M2）
    /** Agent 开始输出（瞬时帧，seq 为 turn 内 streamSeq）。 */
    AGENT_BEGIN(0x20),
    /** Agent 输出增量（瞬时帧，seq 为 turn 内 streamSeq）。 */
    AGENT_DELTA(0x21),
    /** Agent 输出结束（瞬时帧，seq 为 turn 内 streamSeq）；完整内容由 MSG_PUSH 可靠下发。 */
    AGENT_END(0x22),
    /** 工具调用事件（瞬时帧，seq 为 turn 内 streamSeq）。 */
    TOOL_EVENT(0x23),
    /** 工具确认决策（C→S）。 */
    AGENT_DECISION(0x24),
    /** 中断进行中的 Agent 输出（C→S）。 */
    AGENT_INTERRUPT(0x25),

    /** 未知或尚未定义的帧类型。 */
    UNKNOWN(0xFF);

    private final int code;

    ImFrameType(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    /** 按 code 解析；未定义的 code 统一返回 {@link #UNKNOWN}。 */
    public static ImFrameType of(int code) {
        for (ImFrameType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        return UNKNOWN;
    }
}
