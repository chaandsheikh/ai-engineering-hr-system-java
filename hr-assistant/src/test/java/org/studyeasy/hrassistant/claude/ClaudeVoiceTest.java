package org.studyeasy.hrassistant.claude;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.studyeasy.hrassistant.support.ScriptedChatModel.text;
import static org.studyeasy.hrassistant.support.ScriptedChatModel.toolCall;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.studyeasy.hrassistant.support.ClaudeApiTest;
import org.studyeasy.hrassistant.support.FakeHorilla;
import tools.jackson.databind.JsonNode;

/** A spoken paraphrase takes the same Claude path as a typed one. */
class ClaudeVoiceTest extends ClaudeApiTest {

    static final FakeHorilla SPEECH = new FakeHorilla();

    @DynamicPropertySource
    static void speechUrl(DynamicPropertyRegistry registry) {
        registry.add("assistant.voice.speech-url", SPEECH::baseUrl);
    }

    @AfterAll
    static void stop() {
        SPEECH.stop();
    }

    @Test
    void aSpokenParaphraseGoesThroughClaude() throws Exception {
        SPEECH.json("/transcribe", "{\"text\":\"how much annual leave is left\",\"duration_s\":2.0,\"decode_ms\":1,\"transcribe_ms\":1}");
        claude.play(toolCall("get_my_leave_balance", "{}"), text("You have 12 days of Annual Leave left."));
        byte[] clip = new byte[200];
        clip[0] = 0x1A; clip[1] = 0x45; clip[2] = (byte) 0xDF; clip[3] = (byte) 0xA3;
        var response = mvc.perform(asMaya(post("/v1/voice")).contentType("audio/webm").content(clip)).andReturn().getResponse();
        JsonNode body = json.readTree(response.getContentAsString());
        assertThat(body.path("outcome").asString()).isEqualTo("answered");
        assertThat(body.path("route").asString()).isEqualTo("claude");
        assertThat(body.path("tools_used").get(0).asString()).isEqualTo("get_my_leave_balance");
    }
}
