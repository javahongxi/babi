package org.hongxi.babi.im.protocol;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * IM 协议体的 JSON 编解码入口。
 *
 * <p>固定使用 Jackson 3（{@code tools.jackson}），与 {@code babi-spring} 保持一致，
 * 避免 Jackson 2/3 并存。未知字段忽略，便于协议向后兼容地新增字段。
 */
public final class ImJson {

    /** 协议层共享的 mapper（无状态，线程安全）。 */
    public static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private ImJson() {
    }

    public static String toJson(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize IM protocol body: " + e.getMessage(), e);
        }
    }

    public static <T> T fromJson(String json, Class<T> type) {
        try {
            return MAPPER.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to parse IM protocol body: " + e.getMessage(), e);
        }
    }
}
