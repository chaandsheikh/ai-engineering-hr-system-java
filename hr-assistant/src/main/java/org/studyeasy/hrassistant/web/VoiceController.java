package org.studyeasy.hrassistant.web;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.studyeasy.hrassistant.assistant.Replies;
import org.studyeasy.hrassistant.auth.AuthInterceptor;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.dto.ChatResponse;
import org.studyeasy.hrassistant.dto.VoiceResponse;
import org.studyeasy.hrassistant.speech.AudioChecks;
import org.studyeasy.hrassistant.speech.SpeechClient;
import org.studyeasy.hrassistant.speech.SpeechException;
import org.studyeasy.hrassistant.speech.Transcript;

/**
 * One short recorded question. Same secret and same verified identity as /v1/chat;
 * the transcript then goes through the very same answer path. Audio lives in memory for
 * this one request: it is never written to disk, stored or logged.
 */
@RestController
public class VoiceController {

    private static final Logger log = LoggerFactory.getLogger(VoiceController.class);
    private static final String TOO_LARGE = "That recording is too large. Please keep it short.";

    private final AssistantProperties.Voice voice;
    private final SpeechClient speech;
    private final ChatService chat;

    public VoiceController(AssistantProperties props, SpeechClient speech, ChatService chat) {
        this.voice = props.voice();
        this.speech = speech;
        this.chat = chat;
    }

    @PostMapping("/v1/voice")
    public VoiceResponse voice(@RequestAttribute(AuthInterceptor.USER) CurrentUser user, HttpServletRequest request)
            throws IOException {
        long started = System.nanoTime();
        Transcript transcript;
        try {
            if (!voice.enabled()) {
                throw SpeechException.unavailable(SpeechException.UNAVAILABLE);
            }
            String contentType = request.getContentType();
            String kind = AudioChecks.containerOf(contentType);
            if (request.getContentLengthLong() > voice.maxBytes()) {
                throw SpeechException.tooLarge(TOO_LARGE);
            }
            byte[] data = request.getInputStream().readNBytes(voice.maxBytes() + 1);
            if (data.length > voice.maxBytes()) {
                throw SpeechException.tooLarge(TOO_LARGE);
            }
            if (data.length == 0) {
                throw SpeechException.unsupported("The recording was empty. Please try again.");
            }
            AudioChecks.checkMagic(kind, data);
            transcript = speech.transcribe(data, contentType, voice.maxSeconds());
        } catch (SpeechException e) {
            log.info("voice rejected code={} total_ms={}", e.code(), (System.nanoTime() - started) / 1_000_000);
            throw e;
        }

        if (transcript.text().isEmpty()) {
            log.info("voice outcome=no_speech duration_s={} decode_ms={} transcribe_ms={}",
                    transcript.durationS(), transcript.decodeMs(), transcript.transcribeMs());
            return VoiceResponse.noSpeech(Replies.NO_SPEECH);
        }
        String text = transcript.text().length() > 2000 ? transcript.text().substring(0, 2000) : transcript.text();
        ChatResponse answer = chat.answerAndSave(user, text, "voice");
        log.info("voice outcome=answered duration_s={} decode_ms={} transcribe_ms={} total_ms={} intent={}",
                transcript.durationS(), transcript.decodeMs(), transcript.transcribeMs(),
                (System.nanoTime() - started) / 1_000_000, answer.intent());
        return VoiceResponse.answered(answer, transcript.text());
    }
}
