package org.studyeasy.hrassistant.actions;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.studyeasy.hrassistant.support.ApiTest;
import org.studyeasy.hrassistant.support.FakeHorilla;
import org.studyeasy.hrassistant.support.LeaveHorilla;
import tools.jackson.databind.JsonNode;

/**
 * The real Spring AI Anthropic client and the real SDK, talking to a fake Anthropic server, for the proposal: what goes
 * over the wire (two tools that only propose, no token, no name, no id) and how a real Messages API tool_use answer is read.
 * The tool is never run: Claude's call comes back as a card, and Horilla is not written to.
 */
@TestPropertySource(properties = {
        "assistant.claude.api-key=made-up-key-for-the-test",
        "spring.ai.anthropic.api-key=made-up-key-for-the-test"})
class RealProposalTest extends ApiTest {

    static final FakeHorilla ANTHROPIC = new FakeHorilla();
    final LeaveHorilla leave = new LeaveHorilla();

    @DynamicPropertySource
    static void anthropicUrl(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.anthropic.base-url", ANTHROPIC::baseUrl);
    }

    @AfterAll
    static void stop() {
        ANTHROPIC.stop();
    }

    @BeforeEach
    void world() {
        leave.reset();
        HORILLA.respondWith(leave);
        ANTHROPIC.reset();
        jdbc.update("delete from action_audit");
        jdbc.update("delete from action_request");
    }

    private static String toolUse(String name, String input) {
        return "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-sonnet-5-5\","
                + "\"content\":[{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"" + name + "\",\"input\":" + input + "}],"
                + "\"stop_reason\":\"tool_use\",\"stop_sequence\":null,\"usage\":{\"input_tokens\":10,\"output_tokens\":5}}";
    }

    @Test
    void aRealToolUseAnswerBecomesACardAndNothingIsSent() throws Exception {
        java.time.LocalDate monday = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(10)
                .with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        ANTHROPIC.inTurn("/v1/messages", 200, toolUse("propose_leave_request",
                "{\"start_date\":\"" + monday + "\",\"end_date\":\"" + monday.plusDays(1) + "\"}"));
        JsonNode body = askBody("I need two days off, the Monday and Tuesday after next week");
        assertThat(body.path("route").asString()).isEqualTo("action");
        assertThat(body.path("intent").asString()).isEqualTo("action_card");
        JsonNode card = body.path("card");
        assertThat(card.path("kind").asString()).isEqualTo("request");
        assertThat(card.path("lines").get(3).get(1).asString()).isEqualTo("2");
        assertThat(card.path("lines").get(4).get(1).asString()).isEqualTo("12 \u2192 10");
        assertThat(leave.writes).isEmpty(); // a card is not a write

        String sent = new String(ANTHROPIC.seen().get(0).body());
        assertThat(sent).contains("propose_leave_request", "propose_leave_cancellation", "claude-sonnet-5-5",
                "I need two days off, the Monday and Tuesday after next week");
        assertThat(sent).doesNotContain("maya-token", "Collins", "employee_id", "approve_leave", "get_my_leave_balance");
        assertThat(ANTHROPIC.seen()).hasSize(1); // one call, and no second round with a tool result
    }
}
