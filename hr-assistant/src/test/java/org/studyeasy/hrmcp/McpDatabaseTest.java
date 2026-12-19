package org.studyeasy.hrmcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.nio.file.Path;
import java.time.Duration;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;

/**
 * The MCP sign-in store on a real (throwaway) PostgreSQL, after migration V6, provisioned like production. What the
 * H2 tests promise, PostgreSQL keeps: a code and a sign-in request work once even when callers race, tokens are stored
 * hashed and the Horilla token encrypted, revoke and logout end access, and the whole sign-in works over HTTP.
 * Needs Docker: ./mvnw verify -Ppgvector.
 */
@Tag("pgvector")
class McpDatabaseTest extends McpTest {

    @Autowired
    McpStore store;

    /**
     * Its own PostgreSQL, provisioned like production (db/bootstrap.sql as the admin). The role ai_assistant may hold 10
     * connections in all; the other database tests keep two Spring contexts of 5 each, so a third context on their
     * database would be refused.
     */
    static final PostgreSQLContainer DB = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:0.8.7-pg16-trixie").asCompatibleSubstituteFor("postgres"))
            .withUsername("assistant_admin").withPassword("test-only").withDatabaseName("postgres")
            .withEnv("AI_ASSISTANT_DB_PASSWORD", "test-only")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("db", "bootstrap.sql")),
                    "/docker-entrypoint-initdb.d/10-bootstrap.sql")
            .withStartupTimeout(Duration.ofMinutes(3));

    static {
        DB.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://" + DB.getHost() + ":"
                + DB.getMappedPort(5432) + "/ai_assistant_db");
        registry.add("spring.datasource.username", () -> "ai_assistant");
        registry.add("spring.datasource.password", () -> "test-only");
    }

    @Test
    void a_code_and_a_request_work_once_even_when_eight_callers_race() throws Exception {
        long later = clock.instant().getEpochSecond() + 60;
        for (int round = 0; round < 5; round++) {
            String code = "code-" + round;
            store.saveCode(code, JSON.readTree("{\"employee_id\":25}"), later);
            store.savePending("req-" + round, JSON.readTree("{\"client_id\":\"c\"}"), later);
            try (var pool = Executors.newFixedThreadPool(8)) {
                List<CompletableFuture<Boolean>> codes = new ArrayList<>();
                List<CompletableFuture<Boolean>> requests = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    codes.add(CompletableFuture.supplyAsync(() -> store.takeCode(code).isPresent(), pool));
                    requests.add(CompletableFuture.supplyAsync(() -> store.takePending("req-" + code.substring(5)).isPresent(), pool));
                }
                assertThat(codes.stream().filter(CompletableFuture::join).count()).as("code " + round).isEqualTo(1);
                assertThat(requests.stream().filter(CompletableFuture::join).count()).as("request " + round).isEqualTo(1);
            }
        }
    }

    @Test
    void tokens_are_hashed_the_horilla_token_encrypted_and_revoke_and_logout_end_access() {
        long now = clock.instant().getEpochSecond();
        McpSession maya = new McpSession("client-1", 25, "Maya Collins", "employee", "maya-horilla-token", RESOURCE,
                List.of("hr.leave.read"), now + 600);
        store.saveToken("a", maya);
        store.saveToken("b", maya);
        store.saveToken("old", new McpSession("client-1", 25, "Maya Collins", "employee", "x", RESOURCE, List.of("hr.leave.read"), now - 1));
        assertThat(store.session("a")).map(McpSession::horillaToken).contains("maya-horilla-token");
        assertThat(store.session("old")).isEmpty();
        store.revoke("a", "another-client");
        assertThat(store.session("a")).isPresent();
        store.revoke("a", "client-1");
        assertThat(store.session("a")).isEmpty();
        assertThat(store.session("b")).isPresent();
        assertThat(store.revokeEmployee(25)).isEqualTo(1);
        assertThat(store.session("b")).isEmpty();
        String stored = jdbc.queryForList("select token_hash || data from mcp_token").toString();
        assertThat(stored).doesNotContain("maya-horilla-token", "Maya");
        store.purge();
        assertThat(jdbc.queryForObject("select count(*) from mcp_token where expires_at <= ?", Integer.class, now)).isZero();
    }

    @Test
    void the_audit_has_who_which_tool_when_and_the_outcome_only() {
        store.addAudit(new McpStore.AuditLine(clock.instant(), 25, "Maya Collins", "client-1", "get_leave_balance", "ok", 12));
        List<McpStore.AuditLine> lines = store.recentAudit(5);
        assertThat(lines.getLast().text()).isEqualTo("Maya Collins / get_leave_balance / ok");
        assertThat(jdbc.queryForObject("select string_agg(column_name, ',' order by ordinal_position) from information_schema.columns"
                + " where table_name = 'mcp_audit'", String.class)).isEqualTo("id,at,employee_id,user_name,client_id,tool,outcome,ms");
    }

    @Test
    void the_migration_made_exactly_the_five_tables() {
        assertThat(jdbc.queryForObject("select count(*) from information_schema.tables where table_name like 'mcp\\_%'",
                Integer.class)).isEqualTo(5);
    }

    @Test
    void the_whole_sign_in_and_a_call_work_on_postgresql() {
        JsonNode result = result(call(signIn("maya-token"), "get_leave_balance", Map.of())).path("structuredContent");
        assertThat(result.path("balances").get(0).path("available_days").asInt()).isEqualTo(12);
        assertThat(jdbc.queryForObject("select outcome from mcp_audit", String.class)).isEqualTo("ok");
    }
}
