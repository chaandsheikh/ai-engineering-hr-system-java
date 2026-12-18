package org.studyeasy.hrassistant.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;

/** The HTTP tests with a fake Claude behind the real ChatClient, and Claude switched on by a (fake) key. */
@Import(ClaudeApiTest.FakeClaude.class)
@TestPropertySource(properties = "assistant.claude.api-key=test-key-not-real")
public abstract class ClaudeApiTest extends ApiTest {

    @TestConfiguration
    static class FakeClaude {
        // Primary: Spring AI's own ChatClient is then built on the fake model, with the real tool loop and limits.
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
        HORILLA.json("/api/v1/leave/available-leave/", Data.BALANCES);
        HORILLA.json("/api/v1/employee/list/employees/", Data.NAMES);
        HORILLA.json("/api/v1/employee/employee-work-information/", Data.MAYA_WORK);
        HORILLA.json("/api/v1/leave/user-request/", Data.NO_REQUESTS);
    }
}
