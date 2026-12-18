package org.studyeasy.hrassistant.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;

/** application.yml with nothing but the two required values: every other default is the Python one. */
@SpringBootTest(classes = AssistantDefaultsTest.Config.class, properties = {
        "ASSISTANT_SHARED_SECRET=xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx",
        "ASSISTANT_DATABASE_URL=jdbc:h2:mem:y",
        // Defaults only: neither a local .env nor a key in the shell may change them.
        "spring.config.import=optional:file:no-env-file-in-tests[.properties]",
        "ANTHROPIC_API_KEY="})
class AssistantDefaultsTest {

    @Autowired
    AssistantProperties p;

    @Test
    void theApplicationYmlDefaultsMatchThePythonOnes() {
        assertThat(p.horillaBaseUrl()).isEqualTo("http://web:8000");
        assertThat(p.claude().model()).isEqualTo("claude-sonnet-5-5");
        assertThat(p.claude().maxRounds()).isEqualTo(4);
        assertThat(p.claude().deadlineSeconds()).isEqualTo(6.5);
        assertThat(p.claude().active()).isFalse();
        assertThat(p.requestTimeoutSeconds()).isEqualTo(10);
        assertThat(p.retentionDays()).isEqualTo(30);
        assertThat(p.voice().maxBytes()).isEqualTo(1_000_000);
        assertThat(p.voice().maxSeconds()).isEqualTo(30);
        assertThat(p.voice().timeoutSeconds()).isEqualTo(20);
    }

    @EnableConfigurationProperties(AssistantProperties.class)
    static class Config {}
}
