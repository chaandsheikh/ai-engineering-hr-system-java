package org.studyeasy.hrassistant.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;

/** The pgvector tests with a fake Claude behind the real ChatClient (as ClaudeApiTest, on the real database). */
@Import({PgApiTest.TestClock.class, PgClaudeApiTest.FakeClaude.class})
@TestPropertySource(properties = "assistant.claude.api-key=test-key-not-real")
public abstract class PgClaudeApiTest extends PgApiTest {

    @TestConfiguration
    static class FakeClaude {
        @Bean
        @Primary
        ScriptedChatModel scriptedChatModel() {
            return new ScriptedChatModel();
        }
    }

    @Autowired
    protected ScriptedChatModel claude;

    @BeforeEach
    void freshClaude() {
        claude.reset();
    }
}
