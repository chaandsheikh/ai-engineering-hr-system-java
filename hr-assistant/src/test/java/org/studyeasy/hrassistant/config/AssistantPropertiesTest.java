package org.studyeasy.hrassistant.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class AssistantPropertiesTest {

    private static final String SECRET = "x".repeat(40);

    private AssistantProperties make(String secret, String dbUrl, String claudeKey) {
        return new AssistantProperties(secret, dbUrl, "http://web:8000", "", 10, 30, 4000, 30,
                new AssistantProperties.Claude(true, claudeKey, "claude-sonnet-5-5", "low", 1024, 4, 6.5),
                new AssistantProperties.Voice(true, "http://speech:8200", 1_000_000, 30, 20));
    }

    @Test
    void secretsAreHiddenWhenPrinted() {
        AssistantProperties props = make(SECRET, "jdbc:postgresql://secret-host/db", "sk-ant-xyz");
        for (String text : new String[] {props.toString(), props.claude().toString()}) {
            assertThat(text).doesNotContain(SECRET, "sk-ant-xyz", "secret-host");
        }
    }

    @Test
    void missingConfigurationGivesOneClearList() {
        assertThatThrownBy(() -> make("", "", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ASSISTANT_SHARED_SECRET")
                .hasMessageContaining("ASSISTANT_DATABASE_URL");
    }

    @Test
    void aShortSharedSecretIsRejected() {
        assertThatThrownBy(() -> make("too-short", "jdbc:h2:mem:x", "")).hasMessageContaining("at least 32");
    }

    @Test
    void claudeIsOnlyActiveWithAKeyAndTheSwitchOn() {
        assertThat(make(SECRET, "u", "").claude().active()).isFalse();
        assertThat(make(SECRET, "u", "  ").claude().active()).isFalse();
        assertThat(make(SECRET, "u", "key").claude().active()).isTrue();
        var off = new AssistantProperties.Claude(false, "key", "m", "low", 1, 1, 1);
        assertThat(off.active()).isFalse();
    }

    @Test
    void theApplicationRefusesToStartWithOnePlainMessage() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(SettingsCheck.class)
                .withPropertyValues("assistant.shared-secret=", "assistant.database-url=")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class)
                            .rootCause().hasMessageContaining("ASSISTANT_SHARED_SECRET")
                            .hasMessageContaining("ASSISTANT_DATABASE_URL");
                });
    }
}
