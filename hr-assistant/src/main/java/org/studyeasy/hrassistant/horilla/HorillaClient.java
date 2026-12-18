package org.studyeasy.hrassistant.horilla;

import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The only way the assistant reads HR data: Horilla's REST API, as the signed-in user. */
@Component
public class HorillaClient {

    private static final Logger log = LoggerFactory.getLogger(HorillaClient.class);

    private final RestClient http;
    private final RestClient writer;
    private final JsonMapper json;

    /** Used by tests: reads and writes share one client. */
    public HorillaClient(RestClient horillaRestClient, JsonMapper json) {
        this(horillaRestClient, horillaRestClient, json);
    }

    @Autowired
    public HorillaClient(RestClient horillaRestClient, RestClient horillaWriteClient, JsonMapper json) {
        this.http = horillaRestClient;
        this.writer = horillaWriteClient;
        this.json = json;
    }

    private record Raw(int status, String body) {}

    /** What Horilla answered to a write: its status and its JSON (null if there was none). */
    public record Written(int status, JsonNode body) {}

    /**
     * One write as the user (Phase 6; only the leave actions call it, with fixed paths). Any answer below 500 is
     * returned as it is, for the caller to read. A timeout or a lost connection is {@code Unavailable}: the write
     * may have happened, so the caller must look before it writes again. The write client never retries by itself.
     */
    public Written write(String method, String path, String token, Object body) {
        Raw raw;
        try {
            var request = writer.method(org.springframework.http.HttpMethod.valueOf(method)).uri(path)
                    .header("Authorization", "Bearer " + token);
            if (body != null) {
                request = request.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .body(json.writeValueAsString(body));
            }
            raw = request.exchange((req, response) -> new Raw(response.getStatusCode().value(),
                    new String(response.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
        } catch (ResourceAccessException e) {
            log.warn("horilla write {} path={} error={}", isTimeout(e) ? "timeout" : "unreachable", path,
                    e.getCause() == null ? "?" : e.getCause().getClass().getSimpleName());
            throw new HorillaException.Unavailable(isTimeout(e) ? "Horilla took too long to answer."
                    : "Horilla cannot be reached right now.");
        }
        log.info("horilla write method={} path={} status={}", method, path, raw.status());
        JsonNode answer = parse(raw.body());
        if (raw.status() == 401 && (answer == null || !answer.isObject())) {
            throw new HorillaException.NotSignedIn("Please sign in to Horilla again.");
        }
        if (raw.status() >= 500) {
            throw new HorillaException.Unavailable("Horilla could not answer right now.");
        }
        return new Written(raw.status(), answer);
    }

    /** GET a Horilla path with the user's token and map every failure to one of our exceptions. */
    public JsonNode get(String path, String token) {
        Raw raw;
        try {
            raw = http.get()
                    .uri(path)
                    .header("Authorization", "Bearer " + token)
                    .exchange((request, response) -> new Raw(response.getStatusCode().value(),
                            new String(response.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
        } catch (ResourceAccessException e) {
            if (isTimeout(e)) {
                log.warn("horilla timeout path={}", path);
                throw new HorillaException.Unavailable("Horilla took too long to answer.");
            }
            log.warn("horilla unreachable path={} error={}", path, e.getCause() == null ? "?" : e.getCause().getClass().getSimpleName());
            throw new HorillaException.Unavailable("Horilla cannot be reached right now.");
        }

        log.info("horilla path={} status={}", path, raw.status());
        JsonNode body = parse(raw.body());
        if (raw.status() == 200) {
            if (body == null) {
                throw new HorillaException.Unavailable("Horilla sent an answer that could not be read.");
            }
            return body;
        }
        // Horilla uses 401 both for a bad token and, on some views, for "no permission".
        if (raw.status() == 401 && body != null && body.isObject() && body.has("message")) {
            throw new HorillaException.NotAllowed("Your Horilla permissions do not include this.");
        }
        if (raw.status() == 401) {
            throw new HorillaException.NotSignedIn("Please sign in to Horilla again.");
        }
        if (raw.status() == 403) {
            throw new HorillaException.NotAllowed("Your Horilla permissions do not include this.");
        }
        if (raw.status() == 404) {
            throw new HorillaException.NotFound("Horilla has no record of that for you.");
        }
        throw new HorillaException.Unavailable("Horilla could not answer right now.");
    }

    /** Only the HTTP status of a GET, for yes/no questions such as a permission check; -1 when Horilla cannot be reached. */
    public int status(String path, String token) {
        try {
            return http.get()
                    .uri(path)
                    .header("Authorization", "Bearer " + token)
                    .exchange((request, response) -> {
                        response.getBody().readAllBytes();
                        return response.getStatusCode().value();
                    });
        } catch (RuntimeException e) {
            log.warn("horilla status unavailable path={}", path.replaceAll("\\?.*", ""));
            return -1;
        }
    }

    /** Collect the "results" of a paginated Horilla list (page numbers, not "next" URLs). */
    public List<JsonNode> getAll(String path, String token, int maxPages) {
        List<JsonNode> rows = new ArrayList<>();
        for (int page = 1; page <= maxPages; page++) {
            JsonNode data = get(path + "?page=" + page, token);
            data.path("results").forEach(rows::add);
            if (data.path("next").asString("").isEmpty()) {
                break;
            }
        }
        return rows;
    }

    public List<JsonNode> getAll(String path, String token) {
        return getAll(path, token, 10);
    }

    private JsonNode parse(String body) {
        try {
            return body == null || body.isBlank() ? null : json.readTree(body);
        } catch (RuntimeException e) {
            return null; // not JSON, for example a login page
        }
    }

    private static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SocketTimeoutException || t instanceof InterruptedIOException) {
                return true;
            }
        }
        return false;
    }
}
