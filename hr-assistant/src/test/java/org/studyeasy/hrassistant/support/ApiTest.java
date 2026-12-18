package org.studyeasy.hrassistant.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base for the HTTP tests: the real application, a real fake Horilla on a free port, and an
 * in-memory H2 database (the real Flyway migration runs on it). No Claude, no PostgreSQL.
 */
@SpringBootTest(properties = {
        // A local .env file (yours, with real values) must never change a test.
        "spring.profiles.active=test",
        "assistant.shared-secret=" + Data.SECRET,
        "assistant.database-url=jdbc:h2:mem:hrtest;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "assistant.horilla-host-header=localhost:8000",
        "assistant.request-timeout-seconds=2",
        "assistant.policy.worker=false",
        "assistant.policy.files-dir=target/test-policy-files",
        "assistant.claude.api-key=",
        "spring.ai.anthropic.api-key="})
@AutoConfigureMockMvc
public abstract class ApiTest {

    protected static final FakeHorilla HORILLA = new FakeHorilla();

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected JsonMapper json;

    @DynamicPropertySource
    static void horillaUrl(DynamicPropertyRegistry registry) {
        registry.add("assistant.horilla-base-url", HORILLA::baseUrl);
    }

    @AfterAll
    static void noop() {
        // The fake Horilla lives for the whole test run and is reset before each test.
    }

    @BeforeEach
    void freshHorilla() {
        HORILLA.reset();
        HORILLA.json("/api/v1/mobile/home/", Data.MAYA_HOME);
    }

    protected static MockHttpServletRequestBuilder asMaya(MockHttpServletRequestBuilder request) {
        return request.header("X-Assistant-Secret", Data.SECRET).header("X-Horilla-Token", Data.TOKEN);
    }

    protected ResultActions ask(String message) throws Exception {
        return mvc.perform(asMaya(post("/v1/chat")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":" + json.writeValueAsString(message) + "}"));
    }

    protected JsonNode askBody(String message) throws Exception {
        return json.readTree(ask(message).andReturn().getResponse().getContentAsString());
    }
}
