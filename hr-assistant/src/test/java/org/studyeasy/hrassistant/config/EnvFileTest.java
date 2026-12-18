package org.studyeasy.hrassistant.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;

/** A .env file works as an environment: application.yml turns its KEY=value lines into settings. */
@SpringBootTest(classes = EnvFileTest.Config.class, properties = {"spring.profiles.active=test",
        "spring.config.import=optional:file:src/test/resources/env-file-example.txt[.properties]"})
class EnvFileTest {

    @Autowired
    AssistantProperties props;

    @Test
    void valuesFromAnEnvFileReachTheSettings() {
        assertThat(props.horillaBaseUrl()).isEqualTo("http://from-env-file:8000");
        assertThat(props.claude().model()).isEqualTo("from-the-env-file");
        assertThat(props.sharedSecret()).startsWith("from-the-env-file");
    }

    @EnableConfigurationProperties(AssistantProperties.class)
    static class Config {}
}
