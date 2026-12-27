package org.hongxi.babi.spring.config;

/**
 * Configuration properties for speech interaction (ASR + TTS).
 *
 * @param enabled  whether the /api/speech endpoints are served (also requires an API key)
 * @param asrModel DashScope speech recognition model (synchronous, accepts Base64 audio)
 * @param ttsModel DashScope speech synthesis model
 * @param voice    voice id used for synthesis (must match the TTS model)
 */
public record SpeechProperties(
        Boolean enabled,
        String asrModel,
        String ttsModel,
        String voice
) {
    public SpeechProperties {
        if (enabled == null) enabled = true;
        if (asrModel == null || asrModel.isBlank()) asrModel = "qwen-audio-3.1-asr-flash";
        if (ttsModel == null || ttsModel.isBlank()) ttsModel = "cosyvoice-v3-flash";
        if (voice == null || voice.isBlank()) voice = "longanyang";
    }
}
