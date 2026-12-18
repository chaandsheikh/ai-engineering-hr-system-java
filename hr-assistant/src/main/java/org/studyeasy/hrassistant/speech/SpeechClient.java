package org.studyeasy.hrassistant.speech;

import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns a recorded clip into text. Java cannot run faster-whisper, so a tiny Python container
 * (hr-assistant/speech) does only that. It sits on the internal network, and the audio goes
 * there once, in memory, and is never stored.
 */
@Component
public class SpeechClient {

    private static final Logger log = LoggerFactory.getLogger(SpeechClient.class);

    private final RestClient http;
    private final JsonMapper json;

    public SpeechClient(RestClient speechRestClient, JsonMapper json) {
        this.http = speechRestClient;
        this.json = json;
    }

    private record Raw(int status, String body) {}

    public Transcript transcribe(byte[] audio, String contentType, double maxSeconds) {
        Raw raw;
        try {
            raw = http.post()
                    .uri("/transcribe?max_seconds={s}", maxSeconds)
                    .contentType(MediaType.parseMediaType(contentType))
                    .body(audio)
                    .exchange((request, response) -> new Raw(response.getStatusCode().value(),
                            new String(response.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
        } catch (ResourceAccessException e) {
            for (Throwable t = e; t != null; t = t.getCause()) {
                if (t instanceof SocketTimeoutException || t instanceof InterruptedIOException) {
                    throw SpeechException.unavailable("Speech recognition took too long.");
                }
            }
            log.warn("speech service unreachable error={}", e.getCause() == null ? "?" : e.getCause().getClass().getSimpleName());
            throw SpeechException.unavailable(SpeechException.UNAVAILABLE);
        }

        JsonNode body;
        try {
            body = json.readTree(raw.body());
        } catch (RuntimeException e) {
            throw SpeechException.unavailable(SpeechException.UNAVAILABLE);
        }
        if (raw.status() == 200) {
            return new Transcript(body.path("text").asString("").strip(), body.path("duration_s").asDouble(),
                    body.path("decode_ms").asInt(), body.path("transcribe_ms").asInt());
        }
        // The speech service answers errors as {"code": ..., "message": ...}; we keep its code and wording.
        String code = body.path("code").asString("");
        String message = body.path("message").asString(SpeechException.UNAVAILABLE);
        throw switch (code) {
            case "too_long" -> SpeechException.tooLong(message);
            case "unsupported_format" -> SpeechException.unsupported(message);
            default -> SpeechException.unavailable(
                    code.equals("transcription_unavailable") ? message : SpeechException.UNAVAILABLE);
        };
    }
}
