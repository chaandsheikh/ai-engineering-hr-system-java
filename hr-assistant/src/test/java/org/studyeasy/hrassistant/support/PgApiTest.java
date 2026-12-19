package org.studyeasy.hrassistant.support;

import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * The HTTP tests on a throwaway PostgreSQL with pgvector, provisioned like production (db/bootstrap.sql as the
 * admin), and the real search models. Needs Docker: run with ./mvnw verify -Ppgvector.
 */
@Tag("pgvector")
@org.springframework.context.annotation.Import(PgApiTest.TestClock.class)
// The pauses of an action are saved in PostgreSQL here (the H2 tests keep them in memory). One setting for every test on
// this database, so that they share their Spring contexts: the role has 10 connections and each context keeps 5.
@org.springframework.test.context.TestPropertySource(properties = "assistant.actions.checkpoints=postgres")
public abstract class PgApiTest extends ApiTest {

    static final String IMAGE = "pgvector/pgvector:0.8.7-pg16-trixie";
    public static final PostgreSQLContainer DB = new PostgreSQLContainer(
            DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"))
            .withUsername("assistant_admin").withPassword("test-only").withDatabaseName("postgres")
            .withEnv("AI_ASSISTANT_DB_PASSWORD", "test-only")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("db", "bootstrap.sql")),
                    "/docker-entrypoint-initdb.d/10-bootstrap.sql")
            .withStartupTimeout(Duration.ofMinutes(3));

    static {
        DB.start(); // one database for the whole test run; the container is removed when the JVM ends
    }

    @org.springframework.boot.test.context.TestConfiguration
    static class TestClock {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> "jdbc:postgresql://" + DB.getHost() + ":" + DB.getMappedPort(5432) + "/ai_assistant_db");
        registry.add("spring.datasource.username", () -> "ai_assistant");
        registry.add("spring.datasource.password", () -> "test-only");
        registry.add("assistant.policy.model-cache",
                () -> Path.of(System.getProperty("user.home"), ".hr-assistant-models").toString());
    }
}
