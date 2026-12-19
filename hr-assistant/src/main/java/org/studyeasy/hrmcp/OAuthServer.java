package org.studyeasy.hrmcp;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The part of the OAuth 2.1 authorization server a browser or an MCP client talks to (docs/ADR-010-mcp-sign-in.md):
 * metadata, registration, /authorize, /token and /revoke. The person signs in at Horilla, not here: /authorize sends the
 * browser to Horilla's consent page, and the click comes back through {@link Bridge}.
 *
 * <p>Rules kept: PKCE S256 only; the redirect address must match one the client registered, exactly, and it is only ever
 * loopback or on the allow list; an unknown client or address never gets a redirect; every answer carries {@code iss}
 * (RFC 9207); a code is single use and bound to its client, its address and its verifier; the token is made for this
 * server only (RFC 8707) and no refresh token is issued.
 */
@RestController
public class OAuthServer {

    public static final String SCOPE = "hr.leave.read";
    static final long PENDING_SECONDS = 600;
    static final long CODE_SECONDS = 300;
    /** Registration is open (clients register themselves), so it is capped: this many clients, this many a minute. */
    static final int MAX_CLIENTS = 1000;
    static final int REGISTRATIONS_PER_MINUTE = 30;
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final Pattern VERIFIER = Pattern.compile("[A-Za-z0-9._~-]{43,128}");
    private static final Logger log = LoggerFactory.getLogger(OAuthServer.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final McpProperties props;
    private final McpStore store;
    private final JsonMapper json;
    private final Clock clock;
    private final AtomicLong registrationWindow = new AtomicLong();
    private final AtomicInteger registrations = new AtomicInteger();

    public OAuthServer(McpProperties props, McpStore store, JsonMapper json, Clock clock) {
        this.props = props;
        this.store = store;
        this.json = json;
        this.clock = clock;
    }

    static String random(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private long now() {
        return clock.instant().getEpochSecond();
    }

    // Metadata ---------------------------------------------------------------------------------------------------------

    @GetMapping({"/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp"})
    public Map<String, Object> protectedResource() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("resource", props.resource());
        m.put("authorization_servers", List.of(props.issuer()));
        m.put("scopes_supported", List.of(SCOPE));
        m.put("bearer_methods_supported", List.of("header"));
        m.put("resource_name", "Horilla HR (read-only)");
        return m;
    }

    @GetMapping("/.well-known/oauth-authorization-server")
    public Map<String, Object> serverMetadata() {
        String base = props.issuer();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("issuer", base);
        m.put("authorization_endpoint", base + "/authorize");
        m.put("token_endpoint", base + "/token");
        m.put("registration_endpoint", base + "/register");
        m.put("revocation_endpoint", base + "/revoke");
        m.put("scopes_supported", List.of(SCOPE));
        m.put("response_types_supported", List.of("code"));
        m.put("grant_types_supported", List.of("authorization_code"));
        m.put("token_endpoint_auth_methods_supported", List.of("none"));
        m.put("revocation_endpoint_auth_methods_supported", List.of("none"));
        m.put("code_challenge_methods_supported", List.of("S256"));
        m.put("authorization_response_iss_parameter_supported", true);
        return m;
    }

    // Registration (RFC 7591) ------------------------------------------------------------------------------------------

    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody(required = false) JsonNode body) {
        if (body == null || !body.isObject()) {
            return oauthError(HttpStatus.BAD_REQUEST, "invalid_client_metadata", "Send a JSON object.");
        }
        long minute = now() / 60;
        if (registrationWindow.getAndSet(minute) != minute) {
            registrations.set(0);
        }
        if (registrations.incrementAndGet() > REGISTRATIONS_PER_MINUTE || store.clientCount() >= MAX_CLIENTS) {
            return oauthError(HttpStatus.TOO_MANY_REQUESTS, "temporarily_unavailable", "Too many registrations. Try later.");
        }
        List<String> redirects = new ArrayList<>();
        JsonNode uris = body.path("redirect_uris");
        if (!uris.isArray() || uris.isEmpty() || uris.size() > 10) {
            return oauthError(HttpStatus.BAD_REQUEST, "invalid_redirect_uri", "Give 1 to 10 redirect addresses.");
        }
        for (JsonNode uri : uris) {
            if (!uri.isString() || uri.asString().length() > 500 || !redirectAllowed(uri.asString())) {
                return oauthError(HttpStatus.BAD_REQUEST, "invalid_redirect_uri",
                        "This redirect address is not on the allow list.");
            }
            redirects.add(uri.asString());
        }
        String method = body.path("token_endpoint_auth_method").asString("none");
        if (!method.equals("none")) {
            return oauthError(HttpStatus.BAD_REQUEST, "invalid_client_metadata", "Only public clients (none) are offered.");
        }
        List<String> grants = new ArrayList<>();
        body.path("grant_types").forEach(g -> grants.add(g.asString("")));
        if (!grants.isEmpty() && !grants.contains("authorization_code")
                || !Set.of("authorization_code", "refresh_token").containsAll(grants)) {
            return oauthError(HttpStatus.BAD_REQUEST, "invalid_client_metadata", "Only authorization_code is offered.");
        }
        String scope = body.path("scope").asString(SCOPE);
        if (!scope.isBlank() && !Set.of(SCOPE).containsAll(List.of(scope.trim().split("\\s+")))) {
            return oauthError(HttpStatus.BAD_REQUEST, "invalid_client_metadata", "Only " + SCOPE + " is offered.");
        }
        ObjectNode client = json.createObjectNode();
        String clientId = random(18);
        client.put("client_id", clientId);
        client.put("client_id_issued_at", now());
        client.put("client_name", cleanName(body.path("client_name").asString("")));
        client.set("redirect_uris", json.valueToTree(redirects));
        client.set("grant_types", json.valueToTree(List.of("authorization_code")));
        client.set("response_types", json.valueToTree(List.of("code")));
        client.put("token_endpoint_auth_method", "none");
        client.put("scope", SCOPE);
        store.saveClient(clientId, client);
        log.info("mcp client registered name={}", client.path("client_name").asString());
        return ResponseEntity.status(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(client);
    }

    /** What the consent page shows as the app's name: the client says it itself, so it is cut short and made plain. */
    static String cleanName(String name) {
        String plain = name.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").trim();
        plain = plain.length() > 80 ? plain.substring(0, 80) : plain;
        return plain.isEmpty() ? "An MCP client" : plain;
    }

    boolean redirectAllowed(String uri) {
        if (props.allowedRedirects().contains(uri)) {
            return true;
        }
        try {
            URI parsed = new URI(uri);
            return "http".equals(parsed.getScheme()) && parsed.getUserInfo() == null && parsed.getFragment() == null
                    && parsed.getHost() != null && LOOPBACK.contains(parsed.getHost());
        } catch (java.net.URISyntaxException e) {
            return false;
        }
    }

    // Authorization ----------------------------------------------------------------------------------------------------

    @GetMapping("/authorize")
    public ResponseEntity<?> authorize(@RequestParam Map<String, String> q) {
        JsonNode client = store.client(q.getOrDefault("client_id", "")).orElse(null);
        if (client == null) {
            return plain("Unknown client.");
        }
        List<String> registered = new ArrayList<>();
        client.path("redirect_uris").forEach(u -> registered.add(u.asString()));
        String redirect = q.get("redirect_uri");
        boolean explicit = redirect != null;
        if (redirect == null && registered.size() == 1) {
            redirect = registered.getFirst();
        }
        if (redirect == null || !registered.contains(redirect)) {
            return plain("This redirect address was not registered.");  // never redirect to an address nobody registered
        }
        String state = q.get("state");
        if (!"code".equals(q.get("response_type"))) {
            return back(redirect, state, "error", "unsupported_response_type");
        }
        String challenge = q.get("code_challenge");
        if (challenge == null || !challenge.matches("[A-Za-z0-9_-]{43}") || !"S256".equals(q.get("code_challenge_method"))) {
            return back(redirect, state, "error", "invalid_request", "error_description", "PKCE with S256 is required.");
        }
        if (!props.resource().equals(q.get("resource"))) {
            return back(redirect, state, "error", "invalid_target", "error_description",
                    "resource must be this server's /mcp address.");
        }
        String scope = q.getOrDefault("scope", SCOPE).isBlank() ? SCOPE : q.getOrDefault("scope", SCOPE).trim();
        if (!scope.equals(SCOPE)) {
            return back(redirect, state, "error", "invalid_scope", "error_description", "Only " + SCOPE + " is offered.");
        }
        ObjectNode pending = json.createObjectNode();
        pending.put("client_id", client.path("client_id").asString());
        pending.put("client_name", client.path("client_name").asString());
        pending.put("redirect_uri", redirect);
        pending.put("explicit", explicit);
        pending.put("code_challenge", challenge);
        if (state != null) {
            pending.put("state", state);
        }
        pending.set("scopes", json.valueToTree(List.of(SCOPE)));
        pending.put("resource", props.resource());
        String id = random(24);
        store.savePending(id, pending, now() + PENDING_SECONDS);
        String consent = props.horillaPublicUrl().replaceAll("/+$", "") + "/ai-assistant/mcp/authorize/?request=" + id;
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, consent)
                .header(HttpHeaders.CACHE_CONTROL, "no-store").build();
    }

    /** The address a browser goes back to: the registered one, with the answer and {@code iss} (RFC 9207). */
    String redirectBack(String redirect, String state, String... pairs) {
        StringBuilder out = new StringBuilder(redirect).append(redirect.contains("?") ? '&' : '?');
        List<String> all = new ArrayList<>(List.of(pairs));
        if (state != null) {
            all.addAll(List.of("state", state));
        }
        all.addAll(List.of("iss", props.issuer()));
        for (int i = 0; i < all.size(); i += 2) {
            out.append(i == 0 ? "" : "&").append(URLEncoder.encode(all.get(i), StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(all.get(i + 1), StandardCharsets.UTF_8));
        }
        return out.toString();
    }

    private ResponseEntity<?> back(String redirect, String state, String... pairs) {
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, redirectBack(redirect, state, pairs))
                .header(HttpHeaders.CACHE_CONTROL, "no-store").build();
    }

    // Token ------------------------------------------------------------------------------------------------------------

    @PostMapping(value = "/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<?> token(@RequestParam MultiValueMap<String, String> form) {
        String grant = form.getFirst("grant_type");
        if ("refresh_token".equals(grant)) {
            return oauthError(HttpStatus.BAD_REQUEST, "invalid_grant", "Refresh tokens are not issued: sign in again.");
        }
        if (!"authorization_code".equals(grant)) {
            return oauthError(HttpStatus.BAD_REQUEST, "unsupported_grant_type", "Only authorization_code is offered.");
        }
        String clientId = form.getFirst("client_id");
        JsonNode client = clientId == null ? null : store.client(clientId).orElse(null);
        if (client == null) {
            return oauthError(HttpStatus.UNAUTHORIZED, "invalid_client", "Unknown client.");
        }
        String code = form.getFirst("code");
        // The code is taken first: any attempt, right or wrong, uses it up (RFC 9700), and two attempts cannot both win.
        JsonNode data = code == null ? null : store.takeCode(code).orElse(null);
        if (data == null || !data.path("client_id").asString().equals(clientId)) {
            return oauthError(HttpStatus.BAD_REQUEST, "invalid_grant", "The code is unknown, used or expired.");
        }
        if (data.path("explicit").asBoolean() && !data.path("redirect_uri").asString().equals(form.getFirst("redirect_uri"))) {
            return oauthError(HttpStatus.BAD_REQUEST, "invalid_grant", "The redirect address does not match.");
        }
        String resource = form.getFirst("resource");
        if (resource != null && !resource.equals(props.resource())) {
            return oauthError(HttpStatus.BAD_REQUEST, "invalid_target", "resource must be this server's /mcp address.");
        }
        String verifier = form.getFirst("code_verifier");
        if (verifier == null || !VERIFIER.matcher(verifier).matches() || !MessageDigest.isEqual(
                s256(verifier).getBytes(StandardCharsets.UTF_8), data.path("code_challenge").asString().getBytes(StandardCharsets.UTF_8))) {
            return oauthError(HttpStatus.BAD_REQUEST, "invalid_grant", "The code verifier is wrong.");
        }
        store.touchClient(clientId);
        long lifetime = props.sessionMinutes() * 60L;
        String token = random(32);
        store.saveToken(token, new McpSession(clientId, data.path("employee_id").asInt(), data.path("name").asString(),
                data.path("role").asString(), data.path("horilla_token").asString(), props.resource(), List.of(SCOPE),
                now() + lifetime));
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("access_token", token);
        answer.put("token_type", "Bearer");
        answer.put("expires_in", lifetime);
        answer.put("scope", SCOPE);
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").header("Pragma", "no-cache").body(answer);
    }

    static String s256(String verifier) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The app signs out (RFC 7009). Always 200: it does not tell whether the token existed. */
    @PostMapping(value = "/revoke", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<?> revoke(@RequestParam MultiValueMap<String, String> form) {
        String token = form.getFirst("token");
        String clientId = form.getFirst("client_id");
        if (token != null && clientId != null && token.length() < 200) {
            store.revoke(token, clientId);
        }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(Map.of());
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    // Answers ----------------------------------------------------------------------------------------------------------

    static ResponseEntity<Map<String, String>> oauthError(HttpStatus status, String error, String description) {
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(Map.of("error", error, "error_description", description));
    }

    private static ResponseEntity<Map<String, String>> plain(String message) {
        return oauthError(HttpStatus.BAD_REQUEST, "invalid_request", message);
    }
}
