package org.hongxi.babi.spring.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hongxi.babi.spring.config.DashScopeProperties;
import org.hongxi.babi.spring.config.SpeechProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;

/**
 * Speech service backed by DashScope native HTTP APIs.
 *
 * <ul>
 *   <li><b>ASR</b> — {@code qwen-audio-3.1-asr-flash} through the multimodal-generation endpoint,
 *       one synchronous request per recording (audio sent as a Base64 Data URI)</li>
 *   <li><b>TTS</b> — CosyVoice through {@code /api/v1/services/audio/tts/SpeechSynthesizer},
 *       returning the synthesized MP3 bytes</li>
 * </ul>
 *
 * <p>DashScope does not implement the OpenAI {@code /v1/audio/*} endpoints, so both calls are
 * made against the native protocol with the same BYOK key used for chat.
 */
@Service
public class SpeechService {

    private static final Logger log = LoggerFactory.getLogger(SpeechService.class);

    private static final String GENERATION_URL =
            "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation";
    private static final String TTS_URL =
            "https://dashscope.aliyuncs.com/api/v1/services/audio/tts/SpeechSynthesizer";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient client;
    private final String apiKey;
    private final SpeechProperties speech;

    public SpeechService(DashScopeProperties properties) {
        this.apiKey = properties.apiKey();
        this.speech = properties.speech() != null
                ? properties.speech()
                : new SpeechProperties(null, null, null, null);
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * Whether speech endpoints can be served — requires both the config switch and an API key.
     */
    public boolean isEnabled() {
        return Boolean.TRUE.equals(speech.enabled()) && apiKey != null && !apiKey.isBlank();
    }

    /**
     * Transcribes a recorded audio clip into text.
     *
     * @param audio       raw audio bytes as uploaded by the browser
     * @param contentType the upload's content type, used to derive the audio format
     * @return the recognized text (may be empty when nothing was spoken)
     */
    public String transcribe(byte[] audio, String contentType) {
        if (audio == null || audio.length == 0) {
            throw new IllegalArgumentException("音频数据为空");
        }
        String format = resolveFormat(contentType);
        String dataUri = "data:" + mimeOf(format) + ";base64," + Base64.getEncoder().encodeToString(audio);

        ObjectNode root = MAPPER.createObjectNode();
        root.put("model", speech.asrModel());
        ObjectNode input = root.putObject("input");
        ArrayNode messages = input.putArray("messages");
        ObjectNode userMessage = messages.addObject();
        userMessage.put("role", "user");
        ArrayNode content = userMessage.putArray("content");
        ObjectNode audioContent = content.addObject();
        audioContent.put("type", "input_audio");
        audioContent.putObject("input_audio").put("data", dataUri);
        root.putObject("parameters").put("format", format);

        log.debug("ASR request: model={}, format={}, bytes={}", speech.asrModel(), format, audio.length);
        JsonNode response = post(GENERATION_URL, root, Duration.ofSeconds(120));

        JsonNode output = response.path("output");
        String text = output.path("text").asText("");
        if (text.isBlank()) {
            text = output.path("sentence").path("text").asText("");
        }
        return text.trim();
    }

    /**
     * Synthesizes text into MP3 audio.
     *
     * @param text  text to read aloud
     * @param voice voice id; falls back to the configured default when blank
     * @return MP3 bytes
     */
    public byte[] synthesize(String text, String voice) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("待合成文本为空");
        }
        String resolvedVoice = (voice == null || voice.isBlank()) ? speech.voice() : voice;

        ObjectNode root = MAPPER.createObjectNode();
        root.put("model", speech.ttsModel());
        ObjectNode input = root.putObject("input");
        input.put("text", text);
        input.put("voice", resolvedVoice);
        input.put("format", "mp3");
        input.put("sample_rate", 24000);

        log.debug("TTS request: model={}, voice={}, chars={}", speech.ttsModel(), resolvedVoice, text.length());
        JsonNode response = post(TTS_URL, root, Duration.ofSeconds(60));

        JsonNode audio = response.path("output").path("audio");
        String url = audio.path("url").asText("");
        if (!url.isBlank()) {
            return download(url);
        }
        String data = audio.path("data").asText("");
        if (!data.isBlank()) {
            return Base64.getDecoder().decode(data);
        }
        throw new IllegalStateException("语音合成未返回音频: " + response);
    }

    private JsonNode post(String url, ObjectNode body, Duration timeout) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                throw new IllegalStateException("DashScope 调用失败 (HTTP " + response.statusCode() + "): "
                        + extractError(response.body()));
            }
            return MAPPER.readTree(response.body());

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("语音服务调用被中断", e);
        } catch (IOException e) {
            throw new IllegalStateException("语音服务调用失败: " + e.getMessage(), e);
        }
    }

    private byte[] download(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(60))
                    .GET()
                    .build();
            HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() >= 400) {
                throw new IllegalStateException("音频下载失败 (HTTP " + response.statusCode() + ")");
            }
            byte[] body = response.body();
            if (body == null || body.length == 0) {
                throw new IllegalStateException("音频下载结果为空");
            }
            return body;

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("音频下载被中断", e);
        } catch (IOException e) {
            throw new IllegalStateException("音频下载失败: " + e.getMessage(), e);
        }
    }

    /** Extracts DashScope's {@code code}/{@code message} pair from an error body. */
    private static String extractError(String body) {
        if (body == null || body.isBlank()) {
            return "空响应";
        }
        try {
            JsonNode root = MAPPER.readTree(body);
            String message = root.path("message").asText("");
            String code = root.path("code").asText("");
            if (!message.isBlank()) {
                return code.isBlank() ? message : code + " - " + message;
            }
        } catch (Exception ignored) {
            // fall through to the raw body
        }
        return body.length() > 500 ? body.substring(0, 500) + "..." : body;
    }

    /** Maps an upload content type (e.g. {@code audio/webm;codecs=opus}) to a DashScope audio format. */
    static String resolveFormat(String contentType) {
        String type = contentType == null ? "" : contentType.split(";")[0].trim().toLowerCase(Locale.ROOT);
        return switch (type) {
            case "audio/webm" -> "webm";
            case "audio/ogg" -> "ogg";
            case "audio/opus" -> "opus";
            case "audio/wav", "audio/x-wav", "audio/wave" -> "wav";
            case "audio/mpeg", "audio/mp3" -> "mp3";
            case "audio/mp4", "audio/m4a", "audio/x-m4a" -> "mp4";
            case "audio/aac" -> "aac";
            case "audio/flac" -> "flac";
            default -> {
                int idx = type.indexOf('/');
                String subtype = idx >= 0 ? type.substring(idx + 1) : type;
                yield subtype.isBlank() ? "wav" : subtype;
            }
        };
    }

    /** MIME type used when wrapping the audio in a Base64 Data URI. */
    static String mimeOf(String format) {
        return switch (format) {
            case "mp3" -> "audio/mpeg";
            case "m4a", "mp4" -> "audio/mp4";
            default -> "audio/" + format;
        };
    }
}
