package org.studyeasy.hrassistant.claude;

import static org.assertj.core.api.Assertions.assertThat;
import static org.studyeasy.hrassistant.support.ScriptedChatModel.text;
import static org.studyeasy.hrassistant.support.ScriptedChatModel.toolCall;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.studyeasy.hrassistant.support.ClaudeApiTest;
import tools.jackson.databind.JsonNode;

/** The round limit and the deadline end cleanly in the Phase 1 rules, never in an error. */
@TestPropertySource(properties = {"assistant.claude.max-rounds=3", "assistant.claude.deadline-seconds=1"})
class ClaudeLimitsTest extends ClaudeApiTest {

    @Test
    void roundLimitEndsCleanlyWithTheRules() throws Exception {
        claude.play(toolCall("get_my_leave_balance", "{}")); // never stops asking for tools
        var response = ask("how much annual leave is left?").andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(claude.prompts).hasSizeLessThanOrEqualTo(4);
        JsonNode body = json.readTree(response.getContentAsString());
        assertThat(body.path("route").asString()).isEqualTo("rules_fallback");
        assertThat(body.path("reply").asString()).contains("12 days of Annual Leave");
    }

    @Test
    void theDeadlineEndsCleanlyWithTheRules() throws Exception {
        claude.play(toolCall("get_my_leave_balance", "{}"));
        claude.delay(700);
        long started = System.currentTimeMillis();
        var response = ask("how much annual leave is left?").andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(System.currentTimeMillis() - started).isLessThan(4000);
        assertThat(json.readTree(response.getContentAsString()).path("route").asString()).isEqualTo("rules_fallback");
    }

    @Test
    void anAnswerWithinTheLimitsStaysOnTheClaudeRoute() throws Exception {
        claude.play(toolCall("get_my_leave_balance", "{}"), text("You have 12 days of Annual Leave left."));
        assertThat(askBody("how much annual leave is left?").path("route").asString()).isEqualTo("claude");
    }
}
