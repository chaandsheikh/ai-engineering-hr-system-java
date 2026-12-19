package org.studyeasy.hrassistant.claude;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.studyeasy.hrassistant.support.ApiTest;
import org.studyeasy.hrassistant.support.Data;
import org.studyeasy.hrassistant.support.FakeHorilla;
import tools.jackson.databind.JsonNode;

/**
 * The real Spring AI Anthropic client and the real Anthropic SDK, talking to a fake Anthropic server
 * (the base URL points at it), with a made-up key. This checks what really goes over the wire: the model,
 * the five tools, no token or secret, and how a real Messages API answer (tool_use, then text) is read.
 */
@TestPropertySource(properties = {
        "assistant.claude.api-key=made-up-key-for-the-test",
        "spring.ai.anthropic.api-key=made-up-key-for-the-test"})
class RealClaudeClientTest extends ApiTest {

    static final FakeHorilla ANTHROPIC = new FakeHorilla();

    @DynamicPropertySource
    static void anthropicUrl(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.anthropic.base-url", ANTHROPIC::baseUrl);
    }

    @AfterAll
    static void stop() {
        ANTHROPIC.stop();
    }

    private static String message(String stopReason, String contentBlock) {
        return "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-sonnet-5-5\","
                + "\"content\":[" + contentBlock + "],\"stop_reason\":\"" + stopReason
                + "\",\"stop_sequence\":null,\"usage\":{\"input_tokens\":10,\"output_tokens\":5}}";
    }

    private void horillaHasBalances() {
        ANTHROPIC.reset();
        HORILLA.json("/api/v1/leave/available-leave/", Data.BALANCES);
        HORILLA.json("/api/v1/employee/list/employees/", Data.NAMES);
    }

    @Test
    void aWholeToolRoundTripThroughTheRealClient() throws Exception {
        horillaHasBalances();
        ANTHROPIC.inTurn("/v1/messages", 200,
                message("tool_use", "{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"get_my_leave_balance\",\"input\":{}}"),
                message("end_turn", "{\"type\":\"text\",\"text\":\"You have 12 days of Annual Leave left.\"}"));

        JsonNode body = askBody("how much annual leave is left?");

        assertThat(body.path("route").asString()).isEqualTo("claude");
        assertThat(body.path("reply").asString()).isEqualTo("You have 12 days of Annual Leave left.");
        assertThat(body.path("tools_used").get(0).asString()).isEqualTo("get_my_leave_balance");
        // The tool round trip is two requests. The chat notes are written in the background and may add a call of
        // their own after the answer; any other request would be a call too many.
        assertThat(ANTHROPIC.seen().stream().filter(s -> !new String(s.body()).contains("You keep short notes")))
                .hasSize(2);

        String first = new String(ANTHROPIC.seen().get(0).body());
        for (String tool : new String[] {"get_my_leave_balance", "get_my_leave_requests", "get_my_profile",
                "get_my_attendance", "plan_leave"}) {
            assertThat(first).contains("\"" + tool + "\"");
        }
        assertThat(first).contains("claude-sonnet-5-5", "how much annual leave is left?");
        assertThat(first).doesNotContain(Data.TOKEN, Data.SECRET, "Collins", "employee_id");
        // The second request carries Horilla's number back to the model as the tool result.
        assertThat(new String(ANTHROPIC.seen().get(1).body())).contains("available_days");
    }

    @Test
    void anOverloadedClaudeFallsBackToTheRules() throws Exception {
        horillaHasBalances();
        ANTHROPIC.inTurn("/v1/messages", 529, "{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}");

        JsonNode body = askBody("how much annual leave is left?");

        assertThat(body.path("route").asString()).isEqualTo("rules_fallback");
        assertThat(body.path("reply").asString()).startsWith("You have 12 days of Annual Leave");
        assertThat(ANTHROPIC.seen()).hasSize(1); // no retry: the deadline is the user's time
    }
}
