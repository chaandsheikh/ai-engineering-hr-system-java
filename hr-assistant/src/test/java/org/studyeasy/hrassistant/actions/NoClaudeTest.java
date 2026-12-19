package org.studyeasy.hrassistant.actions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.studyeasy.hrassistant.support.ApiTest;
import org.studyeasy.hrassistant.support.Data;
import org.studyeasy.hrassistant.support.LeaveHorilla;
import tools.jackson.databind.JsonNode;

/** Without a Claude key nothing is offered: no card, no list of cards, no answer that counts, and no write. */
class NoClaudeTest extends ApiTest {

    private final LeaveHorilla leave = new LeaveHorilla();

    @BeforeEach
    void world() {
        leave.reset();
        HORILLA.respondWith(leave);
    }

    @Test
    void anActionSentenceGetsTheReadOnlyReplyAndNoCard() throws Exception {
        JsonNode body = askBody("I need 21 and 22 December off");
        assertThat(body.path("card").isNull()).isTrue();
        assertThat(body.path("intent").asString()).isEqualTo("action_not_offered");
        assertThat(body.path("reply").asString()).contains("Leave page");
        assertThat(leave.writes).isEmpty();
    }

    @Test
    void theCardsAreEmptyAndAPressIsRefused() throws Exception {
        var cards = mvc.perform(asMaya(get("/v1/actions/cards"))).andReturn().getResponse();
        assertThat(cards.getStatus()).isEqualTo(200);
        assertThat(json.readTree(cards.getContentAsString()).path("cards")).isEmpty();
        var press = mvc.perform(asMaya(post("/v1/actions/00000000-0000-0000-0000-000000000001"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"card_id\":\"00000000-0000-0000-0000-000000000002\","
                        + "\"hash\":\"" + "0".repeat(64) + "\",\"answer\":\"yes\"}")).andReturn().getResponse();
        assertThat(json.readTree(press.getContentAsString()).path("outcome").asString()).isEqualTo("refused");
        assertThat(leave.writes).isEmpty();
        assertThat(HORILLA.seen()).allMatch(s -> s.method().equals("GET"));
    }

    @Test
    void aTypedYesDoesNothing() throws Exception {
        assertThat(askBody("yes").path("card").isNull()).isTrue();
        assertThat(leave.writes).isEmpty();
    }
}
