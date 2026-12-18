package org.studyeasy.hrassistant.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.studyeasy.hrassistant.support.ApiTest;
import org.studyeasy.hrassistant.support.Data;
import org.studyeasy.hrassistant.support.FakeHorilla;

/** POST /v1/voice with the speech container played by a real fake HTTP server. */
@TestPropertySource(properties = "assistant.voice.timeout-seconds=1")
class VoiceTest extends ApiTest {

    static final FakeHorilla SPEECH = new FakeHorilla();
    static final String WEBM = "audio/webm;codecs=opus";
    static final byte[] CLIP = withMagic(2000);

    @DynamicPropertySource
    static void speechUrl(DynamicPropertyRegistry registry) {
        registry.add("assistant.voice.speech-url", SPEECH::baseUrl);
    }

    @AfterAll
    static void stopSpeech() {
        SPEECH.stop();
    }

    @BeforeEach
    void freshSpeech() {
        SPEECH.reset();
        speechHears("How many annual leave days do I have left?");
        HORILLA.json("/api/v1/leave/available-leave/", Data.BALANCES);
    }

    static byte[] withMagic(int size) {
        byte[] data = new byte[size];
        data[0] = 0x1A;
        data[1] = 0x45;
        data[2] = (byte) 0xDF;
        data[3] = (byte) 0xA3;
        return data;
    }

    static void speechHears(String text) {
        SPEECH.json("/transcribe", "{\"text\":\"" + text + "\",\"duration_s\":2.0,\"decode_ms\":5,\"transcribe_ms\":50}");
    }

    private ResultActions say(byte[] data, String contentType) throws Exception {
        MockHttpServletRequestBuilder request = asMaya(post("/v1/voice")).content(data);
        if (!contentType.isEmpty()) {
            request.contentType(contentType);
        }
        return mvc.perform(request);
    }

    static Stream<Arguments> badHeaders() {
        return Stream.of(Arguments.of(null, null), Arguments.of(null, "maya-token"),
                Arguments.of("w".repeat(40), "maya-token"), Arguments.of(Data.SECRET, null));
    }

    @ParameterizedTest
    @MethodSource("badHeaders")
    void voiceNeedsTheSecretAndATokenLikeChat(String secret, String token) throws Exception {
        MockHttpServletRequestBuilder voice = post("/v1/voice").contentType(WEBM).content(CLIP);
        MockHttpServletRequestBuilder chat = post("/v1/chat").contentType("application/json").content("{\"message\":\"hi\"}");
        for (MockHttpServletRequestBuilder r : new MockHttpServletRequestBuilder[] {voice, chat}) {
            if (secret != null) {
                r.header("X-Assistant-Secret", secret);
            }
            if (token != null) {
                r.header("X-Horilla-Token", token);
            }
            mvc.perform(r).andExpect(status().isUnauthorized());
        }
        assertThat(SPEECH.seen()).isEmpty();
    }

    @Test
    void aTokenHorillaRefusesIsRejected() throws Exception {
        HORILLA.json("/api/v1/mobile/home/", 401, "{}");
        say(CLIP, WEBM).andExpect(status().isUnauthorized());
        assertThat(SPEECH.seen()).isEmpty();
    }

    @Test
    void aSpokenQuestionGoesThroughTheSameAnswerPath() throws Exception {
        say(CLIP, WEBM).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("answered"))
                .andExpect(jsonPath("$.transcript").value("How many annual leave days do I have left?"))
                .andExpect(jsonPath("$.reply", containsString("12 days of Annual Leave")))
                .andExpect(jsonPath("$.intent").value("my_leave_balance"))
                .andExpect(jsonPath("$.route").value("rules"));
        var sent = SPEECH.seen().get(0);
        assertThat(sent.path()).isEqualTo("/transcribe");
        assertThat(sent.body()).hasSize(CLIP.length);
        assertThat(sent.query()).contains("max_seconds=30");
    }

    @Test
    void tooLargeIs413WithACode() throws Exception {
        say(withMagic(1_000_001), WEBM).andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.detail.code").value("too_large"));
        assertThat(SPEECH.seen()).isEmpty();
    }

    @Test
    void aBodyAboveTheRouteCeilingIsRefused() throws Exception {
        say(withMagic(10_000_001), WEBM).andExpect(status().isPayloadTooLarge());
        assertThat(SPEECH.seen()).isEmpty();
    }

    @Test
    void tooLongIs413WithACode() throws Exception {
        SPEECH.json("/transcribe", 413, "{\"code\":\"too_long\",\"message\":\"Please keep it under 30 seconds.\"}");
        say(CLIP, WEBM).andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.detail.code").value("too_long"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"audio/wav", "text/plain", "application/octet-stream", ""})
    void unsupportedFormatIs415(String type) throws Exception {
        say(CLIP, type).andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.detail.code").value("unsupported_format"));
        assertThat(SPEECH.seen()).isEmpty();
    }

    @Test
    void contentThatIsNotWhatItClaimsIs415() throws Exception {
        say("RIFF....WAVEfmt ".getBytes(), WEBM).andExpect(status().isUnsupportedMediaType());
        assertThat(SPEECH.seen()).isEmpty();
    }

    @Test
    void aCorruptClipTheSpeechServiceCannotReadIs415() throws Exception {
        SPEECH.json("/transcribe", 415, "{\"code\":\"unsupported_format\",\"message\":\"That recording could not be read.\"}");
        say(CLIP, WEBM).andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void anEmptyBodyIsRefused() throws Exception {
        say(new byte[0], WEBM).andExpect(status().isUnsupportedMediaType());
    }

    @Test
    void silenceGetsDidntCatchThatAndNothingIsStored() throws Exception {
        speechHears("");
        HORILLA.json("/api/v1/mobile/home/", "{\"employee\":{\"id\":9200,\"name\":\"Sam\"},\"capabilities\":{}}");
        say(CLIP, WEBM).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("no_speech"))
                .andExpect(jsonPath("$.transcript").value("")).andExpect(jsonPath("$.reply", containsString("didn't catch that")))
                .andExpect(jsonPath("$.history_saved").value(false));
        mvc.perform(asMaya(get("/v1/conversations/current"))).andExpect(jsonPath("$.messages").isEmpty());
    }

    @Test
    void aBrokenSpeechServiceGives503() throws Exception {
        SPEECH.json("/transcribe", 500, "{}");
        say(CLIP, WEBM).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail.code").value("transcription_unavailable"));
    }

    @Test
    void aSlowSpeechServiceGives503() throws Exception {
        SPEECH.slow("/transcribe", 3000, "{\"text\":\"late\"}");
        say(CLIP, WEBM).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail.code").value("transcription_unavailable"))
                .andExpect(jsonPath("$.detail.message", containsString("too long")));
    }
}
