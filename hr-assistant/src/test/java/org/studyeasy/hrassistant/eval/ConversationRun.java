package org.studyeasy.hrassistant.eval;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.studyeasy.hrassistant.eval.Conversations.Conversation;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Plays the fixed conversations (conversation_eval/conversations.json) against a RUNNING assistant over HTTP, as
 * real people, and writes one JSON line per question. Nothing is faked: Horilla signs the people in, the assistant
 * answers, Claude (if the assistant has a key) is the real one. It costs tokens: about 100 questions.
 *
 * <pre>
 * set ASSISTANT_SHARED_SECRET=...        (the secret of the running assistant; never read from a file here)
 * ./mvnw -q test-compile org.codehaus.mojo:exec-maven-plugin:3.6.4:java -Dexec.classpathScope=test ^
 *     -Dexec.mainClass=org.studyeasy.hrassistant.eval.ConversationRun ^
 *     -Dexec.args="--assistant http://localhost:8100 --horilla http://localhost:8000 --out conversation_live.jsonl"
 * </pre>
 *
 * Options: --assistant, --horilla, --out, --pause-ms (wait after each answer so that the notes land, default 4000),
 * --only F01,F03 (some conversations, "L01" for the 20-question chat), --no-long. The people's password is
 * EVAL_PASSWORD or, by default, the Northwind demo password. Each conversation starts with Clear chat.
 *
 * What it cannot show: the "memory off" and "whole chat" columns, and the first call's token count, because those
 * need the assistant's internals; the assistant's own log has {@code context=} (our count) and {@code tokens_in}.
 * A "spoken" conversation is played as typed text (the voice path shares the same code, but needs audio).
 */
public final class ConversationRun {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<String, String> LOGINS = Map.of(
            "maya", "maya@northwind.example", "jordan", "jordan@northwind.example", "ravi", "ravi@northwind.example");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String assistant;
    private final String horilla;
    private final String secret;
    private final String password;
    private final long pauseMs;
    private final Map<String, String> tokens = new HashMap<>();

    private ConversationRun(String assistant, String horilla, String secret, String password, long pauseMs) {
        this.assistant = assistant;
        this.horilla = horilla;
        this.secret = secret;
        this.password = password;
        this.pauseMs = pauseMs;
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--")) {
                boolean flag = i + 1 >= args.length || args[i + 1].startsWith("--");
                options.put(args[i].substring(2), flag ? "true" : args[++i]);
            }
        }
        String secret = options.getOrDefault("secret", System.getenv("ASSISTANT_SHARED_SECRET"));
        if (secret == null || secret.isBlank()) {
            System.err.println("Set ASSISTANT_SHARED_SECRET (the secret of the running assistant) or pass --secret.");
            System.exit(2);
        }
        String password = options.getOrDefault("password", System.getenv().getOrDefault("EVAL_PASSWORD", "Northwind@2026"));
        ConversationRun run = new ConversationRun(options.getOrDefault("assistant", "http://localhost:8100"),
                options.getOrDefault("horilla", "http://localhost:8000"), secret, password,
                Long.parseLong(options.getOrDefault("pause-ms", "4000")));
        Path out = Path.of(options.getOrDefault("out", "conversation_live.jsonl"));
        List<String> only = options.containsKey("only") ? List.of(options.get("only").split(",")) : List.of();
        System.exit(run.play(out, only, !options.containsKey("no-long")));
    }

    private int play(Path out, List<String> only, boolean withLong) throws Exception {
        Conversations.Document doc = Conversations.load();
        List<String> lines = new ArrayList<>();
        ObjectNode header = JSON.createObjectNode();
        header.put("run", "conversation_eval");
        header.put("assistant", assistant);
        header.put("started", Instant.now().toString());
        lines.add(JSON.writeValueAsString(header));
        int judged = 0;
        int right = 0;
        int viaClaude = 0;
        int failed = 0;
        for (Conversation c : doc.conversations()) {
            if (!only.isEmpty() && !only.contains(c.id())) {
                continue;
            }
            List<String> asks = c.turns().stream().map(Conversations.Turn::ask).toList();
            JsonNode last = playChat(c.id(), c.who(), asks, c.spoken() != null && c.spoken(), c, lines);
            judged++;
            if (last == null) {
                failed++;
            } else {
                right += last.path("ok").asBoolean() ? 1 : 0;
                viaClaude += "claude".equals(last.path("route").asString()) ? 1 : 0;
            }
        }
        if (withLong && (only.isEmpty() || only.contains("L01"))) {
            Conversation chat = new Conversation("L01", "20 questions", "maya", "follow", List.of(),
                    doc.longGood(), "", false, doc.longChat().stream().map(q -> new Conversations.Turn(q, null, null)).toList());
            JsonNode last = playChat("L01", "maya", doc.longChat(), false, chat, lines);
            judged++;
            if (last == null) {
                failed++;
            } else {
                right += last.path("ok").asBoolean() ? 1 : 0;
                viaClaude += "claude".equals(last.path("route").asString()) ? 1 : 0;
            }
        }
        ObjectNode summary = JSON.createObjectNode();
        summary.put("summary", "judged on the last question of each conversation");
        summary.put("conversations", judged);
        summary.put("right", right);
        summary.put("last_answer_from_claude", viaClaude);
        summary.put("failed_to_run", failed);
        lines.add(JSON.writeValueAsString(summary));
        Files.write(out, lines, StandardCharsets.UTF_8);
        System.err.printf("%d conversations, %d right, %d last answers from Claude, %d failed to run -> %s%n",
                judged, right, viaClaude, failed, out);
        return failed == 0 ? 0 : 1;
    }

    /** One conversation; returns the row of its last question (with "ok"), or null if it could not be played. */
    private JsonNode playChat(String id, String who, List<String> asks, boolean spoken, Conversation c,
                              List<String> lines) throws Exception {
        String token;
        try {
            token = tokenOf(who);
            send("DELETE", "/v1/conversations/current", token, null); // Clear chat: one conversation cannot help the next
        } catch (IOException | InterruptedException | RuntimeException e) {
            lines.add(JSON.writeValueAsString(JSON.createObjectNode().put("id", id).put("error", message(e))));
            return null;
        }
        ObjectNode row = null;
        for (int i = 0; i < asks.size(); i++) {
            row = JSON.createObjectNode();
            row.put("id", id).put("who", who).put("turn", i + 1).put("question", asks.get(i));
            long started = System.nanoTime();
            try {
                HttpResponse<String> response = send("POST", "/v1/chat", token,
                        JSON.writeValueAsString(JSON.createObjectNode().put("message", asks.get(i))));
                row.put("status", response.statusCode());
                JsonNode body = JSON.readTree(response.body());
                row.put("reply", body.path("reply").asString(""));
                row.put("route", body.path("route").asString(""));
                row.put("intent", body.path("intent").asString(""));
                row.set("tools", body.path("tools_used"));
                row.put("sources", body.path("sources").size());
            } catch (IOException | InterruptedException | RuntimeException e) {
                row.put("error", message(e));
            }
            row.put("seconds", Math.round((System.nanoTime() - started) / 10_000_000.0) / 100.0);
            if (i == asks.size() - 1) {
                row.put("kind", c.kind());
                row.put("ok", row.has("reply") && c.judge(row.path("reply").asString()));
                if (spoken) {
                    row.put("spoken_played_as_text", true);
                }
            }
            lines.add(JSON.writeValueAsString(row));
            Thread.sleep(pauseMs); // the notes of this answer are written in the background
        }
        return row;
    }

    private String tokenOf(String who) throws IOException, InterruptedException {
        String cached = tokens.get(who);
        if (cached != null) {
            return cached;
        }
        String body = JSON.writeValueAsString(JSON.createObjectNode().put("username", LOGINS.get(who))
                .put("password", password));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(horilla + "/api/v1/auth/login/"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        String access = JSON.readTree(response.body()).path("access").asString("");
        if (access.isEmpty()) {
            throw new IllegalStateException("Horilla did not sign " + who + " in (HTTP " + response.statusCode() + ")");
        }
        tokens.put(who, access);
        return access;
    }

    private HttpResponse<String> send(String method, String path, String token, String body)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(assistant + path)).timeout(Duration.ofSeconds(30))
                .header("X-Assistant-Secret", secret).header("X-Horilla-Token", token)
                .header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String message(Exception e) {
        return e.getClass().getSimpleName() + ": " + e.getMessage();
    }
}
