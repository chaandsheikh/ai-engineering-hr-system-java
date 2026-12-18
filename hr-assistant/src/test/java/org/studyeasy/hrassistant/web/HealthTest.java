package org.studyeasy.hrassistant.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.studyeasy.hrassistant.support.ApiTest;

class HealthTest extends ApiTest {

    @Test
    void healthIsOpenAndEchoesTheRequestId() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ok"))
                .andExpect(header().exists("X-Request-ID"));
    }

    @Test
    void anIncomingRequestIdIsKept() throws Exception {
        mvc.perform(get("/health").header("X-Request-ID", "abc123")).andExpect(header().string("X-Request-ID", "abc123"));
    }
}
