package org.studyeasy.hrmcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.auth.Identity;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.horilla.HorillaException;
import org.studyeasy.hrassistant.web.ApiException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The routes only Horilla's bridge may call, server to server, with the shared secret: what the consent page shows,
 * the person's click, and Horilla logout. There is no admin or service account here: the secret only lets the bridge
 * hand over the token of somebody who just clicked "Authorise access", and who that is comes from Horilla for that
 * token, never from the request.
 */
@RestController
public class Bridge {

    private static final Logger log = LoggerFactory.getLogger(Bridge.class);

    private final AssistantProperties assistant;
    private final McpStore store;
    private final Identity identity;
    private final OAuthServer oauth;
    private final JsonMapper json;
    private final Clock clock;

    public Bridge(AssistantProperties assistant, McpStore store, Identity identity, OAuthServer oauth,
                  JsonMapper json, Clock clock) {
        this.assistant = assistant;
        this.store = store;
        this.identity = identity;
        this.oauth = oauth;
        this.json = json;
        this.clock = clock;
    }

    private boolean trusted(String sent) {
        return sent != null && MessageDigest.isEqual(sent.getBytes(StandardCharsets.UTF_8),
                assistant.sharedSecret().getBytes(StandardCharsets.UTF_8));
    }

    private static ResponseEntity<Map<String, String>> refuse(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("detail", message));
    }

    private static final String EXPIRED = "This sign-in request has expired. Start again from the app.";

    /** What the consent page shows: the app's name, what it may read, and where the answer goes. */
    @GetMapping("/oauth/bridge/request/{id}")
    public ResponseEntity<?> request(@PathVariable String id, @RequestHeader(value = "X-Assistant-Secret", required = false) String secret) {
        if (!trusted(secret)) {
            return refuse(HttpStatus.UNAUTHORIZED, "not allowed");
        }
        JsonNode data = store.peekPending(id.length() > 64 ? id.substring(0, 64) : id).orElse(null);
        if (data == null) {
            return refuse(HttpStatus.NOT_FOUND, EXPIRED);
        }
        Map<String, Object> shown = new LinkedHashMap<>();
        for (String key : new String[] {"client_name", "redirect_uri", "scopes", "resource"}) {
            shown.put(key, data.get(key));
        }
        return ResponseEntity.ok(shown);
    }

    /** The person clicked "Authorise access" or "Deny" on Horilla's page. */
    @PostMapping("/oauth/bridge/approve")
    public ResponseEntity<?> approve(@RequestBody JsonNode body, @RequestHeader(value = "X-Assistant-Secret", required = false) String secret) {
        if (!trusted(secret)) {
            return refuse(HttpStatus.UNAUTHORIZED, "not allowed");
        }
        String id = cut(body.path("request").asString(""), 64);
        JsonNode pending = store.peekPending(id).orElse(null);
        if (pending == null) {
            return refuse(HttpStatus.NOT_FOUND, EXPIRED);
        }
        if (!"allow".equals(body.path("decision").asString(""))) {
            store.takePending(id);
            log.info("mcp consent denied");
            return redirect(oauth.redirectBack(pending.path("redirect_uri").asString(), state(pending), "error", "access_denied"));
        }
        // Horilla says who this is BEFORE the request is used up: a wrong token does not burn the person's sign-in request.
        CurrentUser who = whoIs(body.path("horilla_token").asString(""));
        if (who == null) {
            return refuse(HttpStatus.UNAUTHORIZED, "Horilla did not confirm who is signed in.");
        }
        JsonNode data = store.takePending(id).orElse(null);
        if (data == null) {
            return refuse(HttpStatus.NOT_FOUND, EXPIRED);
        }
        ObjectNode code = ((ObjectNode) data.deepCopy());
        code.put("employee_id", who.employeeId());
        code.put("name", who.name());
        code.put("role", who.role());
        code.put("horilla_token", who.token());
        String value = OAuthServer.random(32);
        store.saveCode(value, code, clock.instant().getEpochSecond() + OAuthServer.CODE_SECONDS);
        log.info("mcp consent given employee_id={}", who.employeeId());
        return redirect(oauth.redirectBack(data.path("redirect_uri").asString(), state(data), "code", value));
    }

    /** Horilla logout (the bridge's logout signal) ends every MCP sign-in of that person. */
    @PostMapping("/oauth/bridge/logout")
    public ResponseEntity<?> logout(@RequestBody JsonNode body, @RequestHeader(value = "X-Assistant-Secret", required = false) String secret) {
        if (!trusted(secret)) {
            return refuse(HttpStatus.UNAUTHORIZED, "not allowed");
        }
        CurrentUser who = whoIs(body.path("horilla_token").asString(""));
        if (who == null) {
            return refuse(HttpStatus.UNAUTHORIZED, "Horilla did not confirm who is signed in.");
        }
        int count = store.revokeEmployee(who.employeeId());
        log.info("mcp sign-ins ended at logout employee_id={} count={}", who.employeeId(), count);
        return ResponseEntity.ok(Map.of("revoked", count));
    }

    private CurrentUser whoIs(String horillaToken) {
        if (horillaToken.isEmpty() || horillaToken.length() > 4096) {
            return null;
        }
        try {
            return identity.whoIs(horillaToken);
        } catch (HorillaException | ApiException e) {
            return null;
        }
    }

    private static String state(JsonNode pending) {
        return pending.has("state") ? pending.get("state").asString() : null;
    }

    private static String cut(String text, int max) {
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static ResponseEntity<Map<String, String>> redirect(String target) {
        return ResponseEntity.ok(Map.of("redirect", target));
    }
}
