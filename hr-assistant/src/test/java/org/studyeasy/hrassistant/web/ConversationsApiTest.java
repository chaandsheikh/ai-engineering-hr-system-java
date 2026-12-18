package org.studyeasy.hrassistant.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.studyeasy.hrassistant.support.ApiTest;
import org.studyeasy.hrassistant.support.Data;
import tools.jackson.databind.JsonNode;

class ConversationsApiTest extends ApiTest {

    private static final String RAVI_HOME =
            "{\"employee\":{\"id\":9100,\"name\":\"Ravi Kumar\"},\"capabilities\":{\"role\":\"employee\",\"permissions\":{}}}";

    @Test
    void theHistoryIsTheVerifiedEmployeesOwnConversation() throws Exception {
        HORILLA.json("/api/v1/mobile/home/", RAVI_HOME);
        ask("hello").andExpect(status().isOk());
        // A forged employee header changes nothing: the id comes from Horilla.
        mvc.perform(asMaya(get("/v1/conversations/current")).header("X-Employee-Id", "24"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].role").value("user"))
                .andExpect(jsonPath("$.messages[0].content").value("hello"))
                .andExpect(jsonPath("$.messages[1].role").value("assistant"))
                .andExpect(jsonPath("$.messages[0].created_at").exists());
    }

    @Test
    void anotherEmployeeStartsWithAnEmptyHistory() throws Exception {
        HORILLA.json("/api/v1/mobile/home/", "{\"employee\":{\"id\":9101,\"name\":\"Sam\"},\"capabilities\":{}}");
        JsonNode body = json.readTree(mvc.perform(asMaya(get("/v1/conversations/current"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(body.path("conversation_id").isNull()).isTrue();
        assertThat(body.path("messages")).isEmpty();
    }

    @Test
    void theHistoryNeedsAuthentication() throws Exception {
        mvc.perform(get("/v1/conversations/current")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/conversations/current").header("X-Assistant-Secret", Data.SECRET))
                .andExpect(status().isUnauthorized());
        assertThat(HORILLA.seen()).isEmpty();
    }
}
