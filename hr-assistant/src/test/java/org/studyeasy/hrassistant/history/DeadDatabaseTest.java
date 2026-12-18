package org.studyeasy.hrassistant.history;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.studyeasy.hrassistant.support.ApiTest;

/**
 * A database that really is not there (nothing listens on port 1): chat still answers,
 * and the answer says the history was not saved. No PostgreSQL needed.
 */
@TestPropertySource(properties = {
        "assistant.database-url=jdbc:postgresql://127.0.0.1:1/ai_assistant_db",
        "spring.flyway.enabled=false",
        "spring.datasource.hikari.connection-timeout=1000",
        "spring.datasource.hikari.initialization-fail-timeout=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
        "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false"})
class DeadDatabaseTest extends ApiTest {

    @Test
    void chatStillAnswersWithoutTheDatabase() throws Exception {
        long started = System.currentTimeMillis();
        ask("hello").andExpect(status().isOk()).andExpect(jsonPath("$.history_saved").value(false))
                .andExpect(jsonPath("$.conversation_id").value((Object) null))
                .andExpect(jsonPath("$.reply").value(org.hamcrest.Matchers.startsWith("Hello Maya!")));
        org.assertj.core.api.Assertions.assertThat(System.currentTimeMillis() - started).isLessThan(8000);
    }

    @Test
    void historyGives503() throws Exception {
        mvc.perform(asMaya(get("/v1/conversations/current"))).andExpect(status().isServiceUnavailable());
    }
}
