package org.studyeasy.hrassistant.horilla;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.config.HttpClientConfig;
import org.studyeasy.hrassistant.support.FakeHorilla;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The Horilla client against a real HTTP server: headers, error mapping, timeouts, paging. */
class HorillaClientTest {

    static FakeHorilla horilla;
    static HorillaClient client;

    @BeforeAll
    static void start() {
        horilla = new FakeHorilla();
        client = clientFor(horilla.baseUrl(), 1);
    }

    @AfterAll
    static void stop() {
        horilla.stop();
    }

    @BeforeEach
    void reset() {
        horilla.reset();
    }

    static HorillaClient clientFor(String baseUrl, int timeoutSeconds) {
        var props = new AssistantProperties("x".repeat(32), "jdbc:h2:mem:x", baseUrl, "localhost:8000", timeoutSeconds, 30, 4000, 30,
                new AssistantProperties.Claude(false, "", "m", "low", 1024, 4, 6.5),
                new AssistantProperties.Voice(true, "http://speech:8200", 1_000_000, 30, 20));
        var config = new HttpClientConfig();
        return new HorillaClient(config.horillaRestClient(props), config.horillaWriteClient(props), JsonMapper.builder().build());
    }

    @Test
    void theRequestCarriesTheUsersTokenAndHorillasHostName() {
        horilla.json("/api/v1/leave/available-leave/", "{\"results\":[]}");
        client.get("/api/v1/leave/available-leave/", "abc");
        var seen = horilla.seen().get(0);
        assertThat(seen.authorization()).isEqualTo("Bearer abc");
        assertThat(seen.host()).isEqualTo("localhost:8000");
    }

    static List<Arguments> errorCases() {
        return List.of(
                Arguments.of(401, "{\"detail\":\"x\",\"code\":\"token_not_valid\"}", HorillaException.NotSignedIn.class),
                Arguments.of(401, "{\"message\":\"No permission\"}", HorillaException.NotAllowed.class),
                Arguments.of(403, "{\"detail\":\"You do not have permission\"}", HorillaException.NotAllowed.class),
                Arguments.of(404, "{\"error\":\"Employee does not exist\"}", HorillaException.NotFound.class),
                Arguments.of(500, "", HorillaException.Unavailable.class),
                Arguments.of(302, "", HorillaException.Unavailable.class),
                Arguments.of(200, "<html>login</html>", HorillaException.Unavailable.class));
    }

    @ParameterizedTest
    @MethodSource("errorCases")
    void everyFailureMapsToOneOfOurErrors(int status, String body, Class<? extends Throwable> error) {
        horilla.raw("/x", status, body, "application/json");
        assertThatThrownBy(() -> client.get("/x", "t")).isInstanceOf(error);
    }

    @Test
    void aSlowHorillaIsUnavailableWithATooLongMessage() {
        horilla.slow("/slow", 3000, "{}");
        assertThatThrownBy(() -> client.get("/slow", "t")).isInstanceOf(HorillaException.Unavailable.class)
                .hasMessageContaining("too long");
    }

    @Test
    void anUnreachableHorillaIsUnavailable() {
        HorillaClient dead = clientFor("http://127.0.0.1:1", 1);
        assertThatThrownBy(() -> dead.get("/down", "t")).isInstanceOf(HorillaException.Unavailable.class)
                .hasMessageContaining("cannot be reached");
    }

    @Test
    void paginationUsesPageNumbers() {
        horilla.json("/list", "{\"next\":\"http://localhost:8000/list?page=2\",\"results\":[1,2]}");
        List<JsonNode> rows = client.getAll("/list", "t", 1);
        assertThat(rows).hasSize(2);
        assertThat(horilla.seen().get(0).query()).isEqualTo("page=1");
    }

    @Test
    void thePagesStopWhenThereIsNoNext() {
        horilla.json("/list", "{\"next\":null,\"results\":[1,2,3]}");
        assertThat(client.getAll("/list", "t")).hasSize(3);
        assertThat(horilla.seen()).hasSize(1);
    }

    // ---- writes (Phase 6) -------------------------------------------------------------------

    @Test
    void aWriteCarriesTheTokenAndAJsonBodyAndReturnsAnythingBelow500() {
        horilla.raw("/api/v1/leave/user-request/", 400, "{\"non_field_errors\":[\"already\"]}", "application/json");
        var written = client.write("POST", "/api/v1/leave/user-request/", "abc", java.util.Map.of("start_date", "2026-12-21"));
        assertThat(written.status()).isEqualTo(400);
        assertThat(written.body().toString()).contains("already");
        var seen = horilla.seen().get(0);
        assertThat(seen.method()).isEqualTo("POST");
        assertThat(seen.authorization()).isEqualTo("Bearer abc");
        assertThat(new String(seen.body())).isEqualTo("{\"start_date\":\"2026-12-21\"}");
    }

    @Test
    void aWriteThatHorillaFailedOnIsUnavailableBecauseItMayHaveHappened() {
        horilla.raw("/x", 500, "", "application/json");
        assertThatThrownBy(() -> client.write("PUT", "/x", "t", null)).isInstanceOf(HorillaException.Unavailable.class);
    }

    @Test
    void aWriteWhoseAnswerIsLostIsSentOnceNotTwice() {
        // Apache's default would send a PUT or a DELETE again; the write client must not.
        horilla.respondWith((method, path, authorization, body) -> FakeHorilla.LOST);
        for (String method : List.of("PUT", "DELETE", "POST")) {
            horilla.seen(); // the count below is per method
            assertThatThrownBy(() -> client.write(method, "/lost/" + method, "t", null))
                    .isInstanceOf(HorillaException.Unavailable.class);
            assertThat(horilla.seenOn("/lost/" + method)).hasSize(1);
        }
    }

    @Test
    void theReadClientWouldHaveSentALostPutTwice() {
        // Why there is a write client: Apache treats PUT and DELETE as safe to repeat, and says nothing.
        var props = new AssistantProperties("x".repeat(32), "jdbc:h2:mem:x", horilla.baseUrl(), "localhost:8000", 1, 30, 4000, 30,
                new AssistantProperties.Claude(false, "", "m", "low", 1024, 4, 6.5),
                new AssistantProperties.Voice(true, "http://speech:8200", 1_000_000, 30, 20));
        var reading = new HorillaClient(new HttpClientConfig().horillaRestClient(props), JsonMapper.builder().build());
        horilla.respondWith((method, path, authorization, body) -> FakeHorilla.LOST);
        assertThatThrownBy(() -> reading.write("PUT", "/lost/read", "t", null)).isInstanceOf(HorillaException.Unavailable.class);
        assertThat(horilla.seenOn("/lost/read")).hasSizeGreaterThan(1);
    }

    @Test
    void aWriteWithATokenHorillaRefusesIsNotSignedIn() {
        horilla.raw("/x", 401, "<html>login</html>", "text/html");
        assertThatThrownBy(() -> client.write("POST", "/x", "t", null)).isInstanceOf(HorillaException.NotSignedIn.class);
    }
}
