package org.hongxi.babi.spring.controller;

import org.hongxi.babi.spring.service.SpeechService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Map;

/**
 * Speech endpoints for voice interaction (WebFlux).
 *
 * <p>Endpoints:
 * <ul>
 *   <li>{@code POST /api/speech/asr} — raw audio body (Content-Type tells the format) → {@code {"text": "..."}}</li>
 *   <li>{@code POST /api/speech/tts} — JSON body {@code {text, voice?}} → MP3 audio</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/speech")
public class SpeechController {

    private static final Logger log = LoggerFactory.getLogger(SpeechController.class);

    private final SpeechService speechService;

    public SpeechController(SpeechService speechService) {
        this.speechService = speechService;
    }

    /**
     * Speech-to-text. The browser uploads the recording as the raw request body.
     *
     * @param contentType upload content type, used to derive the audio format
     * @param audio       raw audio bytes
     * @return JSON with the recognized text
     */
    @PostMapping(value = "/asr", consumes = MediaType.ALL_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<Map<String, String>> transcribe(
            @RequestHeader(value = HttpHeaders.CONTENT_TYPE, required = false) String contentType,
            @RequestBody Mono<byte[]> audio) {
        requireEnabled();
        return audio
                .flatMap(bytes -> Mono.fromCallable(() -> Map.of("text", speechService.transcribe(bytes, contentType)))
                        .subscribeOn(Schedulers.boundedElastic()));
    }

    /**
     * Text-to-speech.
     *
     * @param body {@code {"text": "...", "voice": "..."}} — voice is optional
     * @return MP3 audio bytes
     */
    @PostMapping(value = "/tts", produces = "audio/mpeg")
    public Mono<ResponseEntity<byte[]>> synthesize(@RequestBody Map<String, String> body) {
        requireEnabled();
        String text = body.getOrDefault("text", "");
        String voice = body.get("voice");
        return Mono.fromCallable(() -> speechService.synthesize(text, voice))
                .subscribeOn(Schedulers.boundedElastic())
                .map(audio -> {
                    HttpHeaders headers = new HttpHeaders();
                    headers.setContentType(MediaType.parseMediaType("audio/mpeg"));
                    headers.setContentLength(audio.length);
                    headers.set(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"speech.mp3\"");
                    return ResponseEntity.ok().headers(headers).body(audio);
                });
    }

    private void requireEnabled() {
        if (!speechService.isEnabled()) {
            throw new IllegalStateException("语音功能未启用，请检查 babi.dashscope.speech 配置与 API Key");
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> handleError(Exception e) {
        log.warn("Speech request failed: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", String.valueOf(e.getMessage())));
    }
}
