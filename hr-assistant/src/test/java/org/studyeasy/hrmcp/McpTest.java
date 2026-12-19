package org.studyeasy.hrmcp;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.studyeasy.hrassistant.support.Data;
import org.studyeasy.hrassistant.support.FakeHorilla;
import org.studyeasy.hrassistant.support.MutableClock;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The MCP server for real: its own Spring context on a free port (the MCP client and the OAuth redirects need a real
 * address), a fake Horilla on another, an in-memory H2 with the real migrations, and plain HTTP clients that do what Claude
 * Code does: 401, register, authorize with PKCE, the consent click (the bridge call Horilla's page makes), the code swap.
 */
@SpringBootTest(classes = HrMcpApplication.class, webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "spring.profiles.active=test,mcp",
        "assistant.shared-secret=" + Data.SECRET,
        "assistant.database-url=jdbc:h2:mem:mcptest;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "assistant.horilla-host-header=localhost:8000",
        "assistant.request-timeout-seconds=6",
        "assistant.claude.api-key=",
        "mcp.horilla-public-url=http://horilla.test",
        "mcp.tool-timeout-seconds=3",
        "mcp.calls-per-minute=600"})
// One Spring context per test class, closed after it: a class with its own settings must not meet another context on the same port.
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.springframework.context.annotation.Import(McpTest.TestClock.class)
public abstract class McpTest {

    protected static final int PORT = freePort();
    protected static final String BASE = "http://localhost:" + PORT;
    protected static final String RESOURCE = BASE + "/mcp";
    protected static final String REDIRECT = "http://localhost:33418/callback";
    protected static final FakeHorilla HORILLA = new FakeHorilla();
    protected static final McpPeople PEOPLE = new McpPeople();
    static {
        HORILLA.respondWith(PEOPLE);
    }

    protected static final JsonMapper JSON = JsonMapper.builder().build();
    private static final SecureRandom RANDOM = new SecureRandom();
    protected static final HttpClient WEB = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    protected MutableClock clock;

    @TestConfiguration
    static class TestClock {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }

    @DynamicPropertySource
    static void address(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("mcp.public-url", () -> BASE);
        registry.add("assistant.horilla-base-url", HORILLA::baseUrl);
    }

    @BeforeEach
    void freshWorld() {
        PEOPLE.reset();
        clock.real();
        for (String table : new String[] {"mcp_token", "mcp_code", "mcp_pending", "mcp_audit"}) {
            jdbc.update("delete from " + table);
        }
    }

    static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // Plain HTTP -------------------------------------------------------------------------------------------------------

    public record Answer(int status, String body, java.net.http.HttpHeaders headers) {
        public JsonNode json() {
            return JSON.readTree(body);
        }

        public String header(String name) {
            return headers.firstValue(name).orElse(null);
        }
    }

    protected static Answer send(HttpRequest.Builder request) {
        try {
            HttpResponse<String> r = WEB.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Answer(r.statusCode(), r.body(), r.headers());
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static Answer get(String path) {
        return send(HttpRequest.newBuilder(URI.create(BASE + path)));
    }

    protected static Answer postJson(String path, Object body, String... headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(BASE + path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        for (int i = 0; i < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        return send(b);
    }

    protected static Answer postForm(String path, Map<String, String> form) {
        StringBuilder out = new StringBuilder();
        form.forEach((k, v) -> out.append(out.isEmpty() ? "" : "&").append(URLEncoder.encode(k, StandardCharsets.UTF_8))
                .append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8)));
        return send(HttpRequest.newBuilder(URI.create(BASE + path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(out.toString())));
    }

    // Sign-in, step by step --------------------------------------------------------------------------------------------

    protected static final Map<String, String> SECRET = Map.of("X-Assistant-Secret", Data.SECRET);

    /** Claude Code registers once and keeps its client id; so do the tests (the registration limit is a minute's worth). */
    private static String shared;

    protected static synchronized String register() {
        if (shared == null || !clientExists(shared)) {
            shared = register(REDIRECT);
        }
        return shared;
    }

    private static boolean clientExists(String id) {
        return authorize(id, "v".repeat(43), RESOURCE).status() == 302;
    }

    protected static String register(String redirect) {
        Answer a = postJson("/register", Map.of("redirect_uris", java.util.List.of(redirect), "client_name", "Claude Code",
                "token_endpoint_auth_method", "none", "grant_types", java.util.List.of("authorization_code"),
                "response_types", java.util.List.of("code")));
        if (a.status() != 201) {
            throw new IllegalStateException("register: " + a.status() + " " + a.body());
        }
        return a.json().path("client_id").asString();
    }

    protected static String verifier() {
        byte[] b = new byte[40];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    protected static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    protected static Answer authorize(String clientId, String verifier, String resource) {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("response_type", "code");
        q.put("client_id", clientId);
        q.put("redirect_uri", REDIRECT);
        q.put("code_challenge", challenge(verifier));
        q.put("code_challenge_method", "S256");
        q.put("state", "st");
        if (resource != null) {
            q.put("resource", resource);
        }
        q.put("scope", "hr.leave.read");
        return authorize(q);
    }

    protected static Answer authorize(Map<String, String> q) {
        StringBuilder out = new StringBuilder("/authorize?");
        q.forEach((k, v) -> out.append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8)).append('&'));
        return get(out.toString());
    }

    /** What Horilla's consent page does when the person clicks: one server-to-server call with the shared secret. */
    protected static Answer consent(String location, String horillaToken, String decision) {
        String request = query(location).get("request");
        return postJson("/oauth/bridge/approve", Map.of("request", request, "decision", decision, "horilla_token", horillaToken),
                "X-Assistant-Secret", Data.SECRET);
    }

    protected static Answer swap(String clientId, String code, String verifier) {
        return postForm("/token", Map.of("grant_type", "authorization_code", "code", code, "redirect_uri", REDIRECT,
                "client_id", clientId, "code_verifier", verifier, "resource", RESOURCE));
    }

    protected static Map<String, String> query(String url) {
        Map<String, String> out = new LinkedHashMap<>();
        String q = URI.create(url).getRawQuery();
        if (q != null) {
            for (String pair : q.split("&")) {
                String[] kv = pair.split("=", 2);
                out.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), URLDecoder.decode(kv.length > 1 ? kv[1] : "", StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    /** The whole flow: register, authorize, Horilla login + "Authorise access", code swap. Returns our token. */
    protected static String signIn(String horillaToken) {
        String clientId = register();
        String verifier = verifier();
        Answer start = authorize(clientId, verifier, RESOURCE);
        if (start.status() != 302) {
            throw new IllegalStateException("authorize: " + start.status() + " " + start.body());
        }
        Answer back = consent(start.header("Location"), horillaToken, "allow");
        if (back.status() != 200) {
            throw new IllegalStateException("consent: " + back.status() + " " + back.body());
        }
        String code = query(back.json().path("redirect").asString()).get("code");
        Answer token = swap(clientId, code, verifier);
        if (token.status() != 200) {
            throw new IllegalStateException("token: " + token.status() + " " + token.body());
        }
        return token.json().path("access_token").asString();
    }

    // MCP, as the evaluator and Claude Code speak it (2026-07-28: no initialize, each request says its version) --------------

    protected static final String PROTOCOL = "2026-07-28";

    protected static Answer rpc(String token, String method, Map<String, Object> params) {
        Map<String, Object> p = new LinkedHashMap<>(params);
        p.put("_meta", Map.of("io.modelcontextprotocol/protocolVersion", PROTOCOL,
                "io.modelcontextprotocol/clientInfo", Map.of("name", "test-client", "version", "1"),
                "io.modelcontextprotocol/clientCapabilities", Map.of()));
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(RESOURCE)).header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream").header("MCP-Protocol-Version", PROTOCOL)
                .header("Mcp-Method", method)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(
                        Map.of("jsonrpc", "2.0", "id", 1, "method", method, "params", p))));
        if (params.get("name") != null) {
            b.header("Mcp-Name", params.get("name").toString());
        }
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return send(b);
    }

    protected static Answer call(String token, String tool, Map<String, Object> arguments) {
        return rpc(token, "tools/call", Map.of("name", tool, "arguments", arguments));
    }

    protected static JsonNode result(Answer answer) {
        return answer.json().path("result");
    }
}
