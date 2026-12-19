package org.studyeasy.hrmcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.studyeasy.hrassistant.support.Data;
import tools.jackson.databind.JsonNode;

/**
 * Check 7 of prompt 7.1, and the OAuth rules around it: what a client sees without a token, how it registers and signs in,
 * what a code, a verifier, a redirect address and a token may and may not do.
 */
class McpSignInTest extends McpTest {

    @Autowired
    McpStore store;

    int status(String token) {
        return rpc(token, "tools/list", Map.of()).status();
    }

    @Test
    void no_token_and_a_wrong_token_are_refused_with_the_resource_metadata() {
        for (String token : new String[] {null, "not-a-token", "x".repeat(500)}) {
            Answer a = rpc(token, "tools/list", Map.of());
            assertThat(a.status()).isEqualTo(401);
            assertThat(a.header("WWW-Authenticate")).contains("resource_metadata=\"" + BASE + "/.well-known/oauth-protected-resource/mcp\"");
        }
    }

    @Test
    void discovery_tells_a_client_everything_it_needs() {
        JsonNode resource = get("/.well-known/oauth-protected-resource/mcp").json();
        assertThat(resource.path("resource").asString()).isEqualTo(RESOURCE);
        assertThat(resource.path("authorization_servers").get(0).asString()).isEqualTo(BASE);
        JsonNode meta = get("/.well-known/oauth-authorization-server").json();
        assertThat(meta.path("issuer").asString()).isEqualTo(BASE);
        assertThat(meta.path("code_challenge_methods_supported")).hasSize(1);
        assertThat(meta.path("code_challenge_methods_supported").get(0).asString()).isEqualTo("S256");
        assertThat(meta.path("authorization_response_iss_parameter_supported").asBoolean()).isTrue();
        assertThat(meta.path("grant_types_supported")).hasSize(1);  // no refresh token
        for (String endpoint : List.of("authorization_endpoint", "token_endpoint", "registration_endpoint", "revocation_endpoint")) {
            assertThat(meta.path(endpoint).asString()).startsWith(BASE + "/");
        }
    }

    @Test
    void the_whole_flow_gives_our_token_for_this_server_and_never_the_horilla_one() {
        String token = signIn("maya-token");
        assertThat(token).isNotEqualTo("maya-token").doesNotContain("maya");
        assertThat(status(token)).isEqualTo(200);
        assertThat(jdbc.queryForObject("select resource from mcp_token", String.class)).isEqualTo(RESOURCE);
    }

    @Test
    void an_expired_token_is_refused() {
        String token = signIn("maya-token");
        assertThat(status(token)).isEqualTo(200);
        clock.advance(Duration.ofMinutes(56));
        assertThat(status(token)).isEqualTo(401);
    }

    @Test
    void a_token_for_another_server_is_refused() {
        store.saveToken("elsewhere", new McpSession("c", 25, "Maya Collins", "employee", "maya-token",
                "http://other.example/mcp", List.of("hr.leave.read"), clock.instant().getEpochSecond() + 600));
        assertThat(status("elsewhere")).isEqualTo(401);
    }

    @Test
    void a_token_without_the_scope_is_refused() {
        store.saveToken("noscope", new McpSession("c", 25, "Maya Collins", "employee", "maya-token", RESOURCE,
                List.of("other.scope"), clock.instant().getEpochSecond() + 600));
        assertThat(status("noscope")).isEqualTo(401);
    }

    @Test
    void authorize_only_issues_codes_for_this_server() {
        Answer a = authorize(register(), verifier(), "http://other.example/mcp");
        assertThat(a.status()).isEqualTo(302);
        Map<String, String> q = query(a.header("Location"));
        assertThat(q).containsEntry("error", "invalid_target").containsEntry("state", "st").containsEntry("iss", BASE);
        assertThat(authorize(register(), verifier(), null).header("Location")).contains("error=invalid_target");
    }

    @Test
    void only_s256_is_accepted() {
        Map<String, String> q = new java.util.LinkedHashMap<>(Map.of("response_type", "code", "client_id", register(),
                "redirect_uri", REDIRECT, "code_challenge", challenge(verifier()), "code_challenge_method", "plain",
                "resource", RESOURCE, "state", "s"));
        assertThat(query(authorize(q).header("Location"))).containsEntry("error", "invalid_request");
        q.remove("code_challenge_method");
        assertThat(query(authorize(q).header("Location"))).containsEntry("error", "invalid_request");
        q.put("code_challenge_method", "S256");
        q.remove("code_challenge");
        assertThat(query(authorize(q).header("Location"))).containsEntry("error", "invalid_request");
    }

    @Test
    void an_unknown_client_or_an_unregistered_redirect_never_gets_a_redirect() {
        Map<String, String> q = new java.util.LinkedHashMap<>(Map.of("response_type", "code", "client_id", "nobody",
                "redirect_uri", REDIRECT, "code_challenge", challenge(verifier()), "code_challenge_method", "S256",
                "resource", RESOURCE));
        Answer unknown = authorize(q);
        assertThat(unknown.status()).isEqualTo(400);
        assertThat(unknown.header("Location")).isNull();
        q.put("client_id", register());
        q.put("redirect_uri", "http://localhost:44444/elsewhere");
        Answer other = authorize(q);
        assertThat(other.status()).isEqualTo(400);
        assertThat(other.header("Location")).isNull();
    }

    @Test
    void a_code_works_once_and_only_with_the_right_pkce_verifier() {
        String clientId = register();
        String verifier = verifier();
        Answer start = authorize(clientId, verifier, RESOURCE);
        String code = query(consent(start.header("Location"), "maya-token", "allow").json().path("redirect").asString()).get("code");
        assertThat(swap(clientId, code, "A".repeat(43)).status()).isEqualTo(400);
        // A wrong verifier uses the code up (RFC 9700): guessing is not free, and the right verifier is too late.
        Answer late = swap(clientId, code, verifier);
        assertThat(late.status()).isEqualTo(400);
        assertThat(late.json().path("error").asString()).isEqualTo("invalid_grant");

        String second = verifier();
        Answer again = authorize(clientId, second, RESOURCE);
        String code2 = query(consent(again.header("Location"), "maya-token", "allow").json().path("redirect").asString()).get("code");
        Answer first = swap(clientId, code2, second);
        assertThat(first.status()).isEqualTo(200);
        assertThat(first.json().has("refresh_token")).isFalse();
        assertThat(first.header("Cache-Control")).contains("no-store");
        Answer twice = swap(clientId, code2, second);
        assertThat(twice.status()).isEqualTo(400);
        assertThat(twice.json().path("error").asString()).isEqualTo("invalid_grant");
        assertThat(consent(start.header("Location"), "maya-token", "allow").status()).isEqualTo(404);  // the request is used up too
    }

    @Test
    void a_code_cannot_be_used_by_another_client_or_with_another_redirect_or_resource() {
        String clientId = register();
        String other = register(REDIRECT.replace("33418", "33419"));
        String verifier = verifier();
        String code = query(consent(authorize(clientId, verifier, RESOURCE).header("Location"), "maya-token", "allow").json()
                .path("redirect").asString()).get("code");
        assertThat(swap(other, code, verifier).status()).isEqualTo(400);  // another client: the code is used up
        String code2 = query(consent(authorize(clientId, verifier, RESOURCE).header("Location"), "maya-token", "allow").json()
                .path("redirect").asString()).get("code");
        Answer wrongRedirect = postForm("/token", Map.of("grant_type", "authorization_code", "code", code2,
                "redirect_uri", "http://localhost:1/x", "client_id", clientId, "code_verifier", verifier));
        assertThat(wrongRedirect.status()).isEqualTo(400);
        String code3 = query(consent(authorize(clientId, verifier, RESOURCE).header("Location"), "maya-token", "allow").json()
                .path("redirect").asString()).get("code");
        Answer wrongResource = postForm("/token", Map.of("grant_type", "authorization_code", "code", code3, "redirect_uri", REDIRECT,
                "client_id", clientId, "code_verifier", verifier, "resource", "http://other.example/mcp"));
        assertThat(wrongResource.json().path("error").asString()).isEqualTo("invalid_target");
    }

    @Test
    void the_answer_carries_iss_and_the_state_and_the_code() {
        String clientId = register();
        Answer back = consent(authorize(clientId, verifier(), RESOURCE).header("Location"), "maya-token", "allow");
        Map<String, String> q = query(back.json().path("redirect").asString());
        assertThat(q).containsEntry("state", "st").containsEntry("iss", BASE);
        assertThat(q.get("code")).hasSizeGreaterThan(30);
        assertThat(back.json().path("redirect").asString()).startsWith(REDIRECT + "?");
    }

    @Test
    void signing_out_and_horilla_logout_end_access() {
        String clientId = register();
        String appToken = signIn("maya-token");
        String other = signIn("maya-token");
        String ravi = signIn("ravi-token");
        assertThat(List.of(status(appToken), status(other), status(ravi))).containsExactly(200, 200, 200);
        // Another client cannot sign this one out; the right one can. Always 200.
        assertThat(postForm("/revoke", Map.of("token", appToken, "client_id", clientId + "x")).status()).isEqualTo(200);
        assertThat(status(appToken)).isEqualTo(200);
        String owner = jdbc.queryForObject("select client_id from mcp_token where token_hash = ?", String.class, Sealer.digest(appToken));
        assertThat(postForm("/revoke", Map.of("token", appToken, "client_id", owner)).status()).isEqualTo(200);
        assertThat(List.of(status(appToken), status(other))).containsExactly(401, 200);  // only the signed-out app lost access
        Answer logout = postJson("/oauth/bridge/logout", Map.of("horilla_token", "maya-token"), "X-Assistant-Secret", Data.SECRET);
        assertThat(logout.json().path("revoked").asInt()).isEqualTo(1);
        assertThat(List.of(status(other), status(ravi))).containsExactly(401, 200);  // Ravi is still signed in
        // An ended sign-in keeps nothing of the person's Horilla token, not even encrypted.
        assertThat(jdbc.queryForObject("select count(*) from mcp_token where employee_id = 25 and data <> ''", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from mcp_token where employee_id = 26 and data <> ''", Integer.class)).isEqualTo(1);
    }

    @Test
    void the_bridge_routes_need_the_shared_secret_and_a_real_horilla_login() {
        String clientId = register();
        Answer start = authorize(clientId, verifier(), RESOURCE);
        String request = query(start.header("Location")).get("request");
        Map<String, String> body = Map.of("request", request, "decision", "allow", "horilla_token", "maya-token");
        assertThat(postJson("/oauth/bridge/approve", body).status()).isEqualTo(401);
        assertThat(postJson("/oauth/bridge/approve", body, "X-Assistant-Secret", "wrong").status()).isEqualTo(401);
        assertThat(get("/oauth/bridge/request/" + request).status()).isEqualTo(401);
        assertThat(postJson("/oauth/bridge/logout", Map.of("horilla_token", "maya-token")).status()).isEqualTo(401);
        // A made-up Horilla token: Horilla does not know it, so nobody is signed in...
        assertThat(consent(start.header("Location"), "forged-token", "allow").status()).isEqualTo(401);
        // ...and the person's own request is not used up by that failed try.
        assertThat(consent(start.header("Location"), "maya-token", "allow").status()).isEqualTo(200);
        assertThat(postForm("/oauth/internal/token", Map.of()).status()).isNotEqualTo(200);  // there is no such door
    }

    @Test
    void the_consent_page_can_read_what_the_app_asked_for() {
        Answer start = authorize(register(), verifier(), RESOURCE);
        String request = query(start.header("Location")).get("request");
        assertThat(start.header("Location")).startsWith("http://horilla.test/ai-assistant/mcp/authorize/?request=");
        Answer shown = send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(BASE + "/oauth/bridge/request/" + request))
                .header("X-Assistant-Secret", Data.SECRET));
        assertThat(shown.json().path("client_name").asString()).isEqualTo("Claude Code");
        assertThat(shown.json().path("redirect_uri").asString()).isEqualTo(REDIRECT);
        assertThat(shown.json().path("scopes").get(0).asString()).isEqualTo("hr.leave.read");
        assertThat(shown.body()).doesNotContain("code_challenge");
    }

    @Test
    void deny_sends_the_browser_back_with_access_denied_and_no_code() {
        Answer back = consent(authorize(register(), verifier(), RESOURCE).header("Location"), "maya-token", "deny");
        Map<String, String> q = query(back.json().path("redirect").asString());
        assertThat(q).containsEntry("error", "access_denied").containsEntry("iss", BASE).containsEntry("state", "st").doesNotContainKey("code");
        assertThat(jdbc.queryForObject("select count(*) from mcp_code", Integer.class)).isZero();
    }

    @Test
    void only_loopback_or_allow_listed_redirects_can_register() {
        for (String uri : List.of("https://attacker.example/cb", "http://attacker.example/cb", "http://localhost.evil.example/cb",
                "http://user@localhost/cb", "http://localhost/cb#frag", "javascript:alert(1)", "myapp://cb")) {
            Answer a = postJson("/register", Map.of("redirect_uris", List.of(uri), "client_name", "x", "token_endpoint_auth_method", "none"));
            assertThat(a.status()).as(uri).isEqualTo(400);
            assertThat(a.json().path("error").asString()).isEqualTo("invalid_redirect_uri");
        }
        for (String uri : List.of("http://localhost:1/cb", "http://127.0.0.1:55/cb", "http://[::1]:8080/cb")) {
            assertThat(postJson("/register", Map.of("redirect_uris", List.of(uri), "client_name", "x")).status()).as(uri).isEqualTo(201);
        }
        assertThat(postJson("/register", Map.of("redirect_uris", List.of(), "client_name", "x")).status()).isEqualTo(400);
        assertThat(postJson("/register", Map.of("redirect_uris", List.of(REDIRECT), "token_endpoint_auth_method",
                "client_secret_basic")).status()).isEqualTo(400);
    }

    @Test
    void a_clients_own_name_is_cut_short_and_made_plain() {
        Answer a = postJson("/register", Map.of("redirect_uris", List.of(REDIRECT), "client_name", "Evil\n\t<b>" + "x".repeat(200)));
        assertThat(a.json().path("client_name").asString()).hasSizeLessThanOrEqualTo(80).doesNotContain("\n", "\t");
    }

    @Test
    void registration_is_capped_so_nobody_can_fill_the_table() {
        clock.on("2026-12-01");
        jdbc.update("delete from mcp_client");
        int ok = 0;
        Answer last = null;
        for (int i = 0; i < OAuthServer.REGISTRATIONS_PER_MINUTE + 5; i++) {
            last = postJson("/register", Map.of("redirect_uris", List.of(REDIRECT), "client_name", "x"));
            ok += last.status() == 201 ? 1 : 0;
        }
        assertThat(ok).isEqualTo(OAuthServer.REGISTRATIONS_PER_MINUTE);
        assertThat(last.status()).isEqualTo(429);
        clock.advance(Duration.ofMinutes(1));
        assertThat(postJson("/register", Map.of("redirect_uris", List.of(REDIRECT), "client_name", "x")).status()).isEqualTo(201);
    }

    @Test
    void a_client_that_keeps_signing_in_is_not_purged_but_an_idle_one_is() {
        String busy = register();
        String idle = register(REDIRECT.replace("33418", "33420"));
        clock.advance(Duration.ofDays(20));
        signIn("maya-token");  // signs in with the shared client: its 30 days start again
        clock.advance(Duration.ofDays(20));
        store.purge();
        assertThat(store.client(busy)).isPresent();
        assertThat(store.client(idle)).isEmpty();  // 40 days without a sign-in
    }

    @Test
    void there_is_no_admin_or_service_account_anywhere() {
        for (String field : McpProperties.class.getRecordComponents().length == 0 ? new String[0]
                : java.util.Arrays.stream(McpProperties.class.getRecordComponents()).map(c -> c.getName()).toArray(String[]::new)) {
            assertThat(field).doesNotContainIgnoringCase("admin").doesNotContainIgnoringCase("service")
                    .doesNotContainIgnoringCase("password");
        }
        for (String person : List.of("maya-token", "jordan-token", "ravi-token")) {
            call(signIn(person), "get_leave_balance", Map.of());
        }
        // Every single call to Horilla carried the token of the person it was for.
        assertThat(PEOPLE.calls.stream().map(McpPeople.Call::token).distinct()).containsExactlyInAnyOrder("maya-token",
                "jordan-token", "ravi-token");
    }

    @Test
    void tokens_are_kept_hashed_and_the_horilla_token_encrypted() {
        String token = signIn("maya-token");
        String clientId = register();
        String verifier = verifier();
        String code = query(consent(authorize(clientId, verifier, RESOURCE).header("Location"), "maya-token", "allow").json()
                .path("redirect").asString()).get("code");
        String everything = jdbc.queryForList("select token_hash || data || client_id || resource from mcp_token").toString()
                + jdbc.queryForList("select code_hash || data from mcp_code") + jdbc.queryForList("select data from mcp_pending");
        assertThat(everything).doesNotContain(token, "maya-token", code, "Maya", "Collins");
        assertThat(jdbc.queryForObject("select token_hash from mcp_token", String.class)).isEqualTo(Sealer.digest(token)).hasSize(64);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer", "Bearer ", "Basic abc", "bearer"})
    void other_kinds_of_credentials_are_refused(String header) {
        java.net.http.HttpRequest.Builder b = java.net.http.HttpRequest.newBuilder(java.net.URI.create(RESOURCE))
                .header("Content-Type", "application/json").header("Authorization", header)
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{}"));
        assertThat(send(b).status()).isEqualTo(401);
    }
}
