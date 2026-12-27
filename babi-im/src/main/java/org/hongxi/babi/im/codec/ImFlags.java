package org.hongxi.babi.im.codec;

/**
 * 帧头 {@code flags} 位定义。
 *
 * <p>可靠帧（不带 {@link #TRANSIENT}）才是可靠投递机制的对象；
 * 瞬时帧允许在任何时刻丢弃。
 */
public final class ImFlags {

    /** 接收方必须回 ACK。 */
    public static final int NEED_ACK = 0x01;

    /** 重传帧，接收方仍按 seq 幂等处理。 */
    public static final int RETRANSMIT = 0x02;

    /** 瞬时帧：不落库、不占 serverSeq、不 ACK、丢失不补。 */
    public static final int TRANSIENT = 0x04;

    private ImFlags() {
    }
}
