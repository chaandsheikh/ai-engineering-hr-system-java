package org.studyeasy.hrassistant.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.studyeasy.hrassistant.support.ApiTest;
import org.studyeasy.hrassistant.support.Data;

/** Who is asking is Horilla's answer for the forwarded token, never the request body. */
class IdentityTest extends ApiTest {

    private static final String HI = "{\"message\":\"hi\"}";

    @Test
    void missingSecretIsRejectedBeforeHorillaIsCalled() throws Exception {
        mvc.perform(post("/v1/chat").header("X-Horilla-Token", "t").contentType(MediaType.APPLICATION_JSON).content(HI))
                .andExpect(status().isUnauthorized());
        assertThat(HORILLA.seen()).isEmpty();
    }

    @Test
    void wrongSecretIsRejectedBeforeHorillaIsCalled() throws Exception {
        mvc.perform(post("/v1/chat").header("X-Assistant-Secret", "w".repeat(40)).header("X-Horilla-Token", "t")
                .contentType(MediaType.APPLICATION_JSON).content(HI)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Not allowed"));
        assertThat(HORILLA.seen()).isEmpty();
    }

    @Test
    void missingTokenIsRejected() throws Exception {
        mvc.perform(post("/v1/chat").header("X-Assistant-Secret", Data.SECRET).contentType(MediaType.APPLICATION_JSON)
                .content(HI)).andExpect(status().isUnauthorized());
        assertThat(HORILLA.seen()).isEmpty();
    }

    @Test
    void invalidOrExpiredTokenIsRejected() throws Exception {
        HORILLA.json("/api/v1/mobile/home/", 401, "{\"detail\":\"Given token not valid\",\"code\":\"token_not_valid\"}");
        mvc.perform(asMaya(post("/v1/chat")).contentType(MediaType.APPLICATION_JSON).content(HI))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Please sign in to Horilla again."));
    }

    @Test
    void identityComesFromHorillaWithTheForwardedTokenAndHostHeader() throws Exception {
        mvc.perform(asMaya(post("/v1/chat")).contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reply", startsWith("Hello Maya!")));
        var call = HORILLA.seen().get(0);
        assertThat(call.authorization()).isEqualTo("Bearer maya-token");
        assertThat(call.host()).isEqualTo("localhost:8000");
    }

    @Test
    void forgedIdentityHeadersAreIgnoredAndForgedBodyFieldsAreRefused() throws Exception {
        mvc.perform(asMaya(post("/v1/chat")).header("X-Employee-Id", "24").header("X-Role", "hrexec")
                .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"hello\"}"))
                .andExpect(jsonPath("$.reply", startsWith("Hello Maya!")));
        mvc.perform(asMaya(post("/v1/chat")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"hello\",\"employee_id\":24,\"role\":\"hrexec\"}"))
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void horillaDownDuringTheIdentityCheckGives503() throws Exception {
        HORILLA.json("/api/v1/mobile/home/", 500, "{}");
        mvc.perform(asMaya(post("/v1/chat")).contentType(MediaType.APPLICATION_JSON).content(HI))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void anUnreadableIdentityAnswerGives503() throws Exception {
        HORILLA.json("/api/v1/mobile/home/", "{\"unexpected\":true}");
        mvc.perform(asMaya(post("/v1/chat")).contentType(MediaType.APPLICATION_JSON).content(HI))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("Horilla sent an answer that could not be read."));
    }

    @Test
    void everyV1RouteNeedsTheSecret() throws Exception {
        mvc.perform(get("/v1/conversations/current")).andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/voice").contentType("audio/webm").content(new byte[] {1})).andExpect(status().isUnauthorized());
        assertThat(HORILLA.seen()).isEmpty();
    }
}
