package org.studyeasy.hrassistant.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A tiny real HTTP server that plays Horilla (or the speech service) in tests. Using a real server,
 * not a mock, means the Host header, the timeouts and the status codes are the real thing.
 */
public class FakeHorilla {

    public record Reply(int status, String body, long delayMs, String contentType) {}

    public record Seen(String method, String path, String query, String authorization, String host, byte[] body) {}

    private final HttpServer server;
    private final Map<String, Reply> routes = new ConcurrentHashMap<>();
    // A route for one signed-in person only: the key is the whole Authorization header, a space, and the path.
    private final Map<String, Reply> personal = new ConcurrentHashMap<>();
    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private final Map<String, List<Reply>> queues = new ConcurrentHashMap<>();
    private final Map<String, Integer> asked = new ConcurrentHashMap<>();
    private volatile Responder responder;

    /** A fake with a memory of its own (Phase 6: the leave API that changes). It answers first; null means "not mine". */
    public interface Responder {
        Reply respond(String method, String path, String authorization, String body);
    }

    /** What a Responder returns to drop the connection without an answer: the write may have happened, the reply is lost. */
    public static final Reply LOST = new Reply(0, "", 0, "application/json");

    public FakeHorilla respondWith(Responder responder) {
        this.responder = responder;
        return this;
    }

    public FakeHorilla() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", this::handle);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void stop() {
        server.stop(0);
    }

    public void reset() {
        responder = null;
        routes.clear();
        personal.clear();
        queues.clear();
        asked.clear();
        seen.clear();
    }

    public FakeHorilla json(String path, int status, String body) {
        routes.put(path, new Reply(status, body, 0, "application/json"));
        return this;
    }

    /** Answers a path with these replies in turn (the last one repeats). */
    public FakeHorilla inTurn(String path, int status, String... bodies) {
        queues.put(path, java.util.Arrays.stream(bodies)
                .map(b -> new Reply(status, b, 0, "application/json")).toList());
        return this;
    }

    /** Answers a path with this body for the person who holds this token only. Other people get the plain route. */
    public FakeHorilla jsonFor(String token, String path, int status, String body) {
        personal.put("Bearer " + token + " " + path, new Reply(status, body, 0, "application/json"));
        return this;
    }

    public FakeHorilla jsonFor(String token, String path, String body) {
        return jsonFor(token, path, 200, body);
    }

    public FakeHorilla json(String path, String body) {
        return json(path, 200, body);
    }

    public FakeHorilla slow(String path, long delayMs, String body) {
        routes.put(path, new Reply(200, body, delayMs, "application/json"));
        return this;
    }

    public FakeHorilla raw(String path, int status, String body, String contentType) {
        routes.put(path, new Reply(status, body, 0, contentType));
        return this;
    }

    public List<Seen> seen() {
        return List.copyOf(seen);
    }

    public List<Seen> seenOn(String pathPart) {
        return seen.stream().filter(s -> s.path().contains(pathPart)).toList();
    }

    private void handle(HttpExchange ex) throws IOException {
        byte[] body = ex.getRequestBody().readAllBytes();
        seen.add(new Seen(ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestURI().getQuery(),
                ex.getRequestHeaders().getFirst("Authorization"), ex.getRequestHeaders().getFirst("Host"), body));
        String path = ex.getRequestURI().getPath();
        List<Reply> turns = queues.get(path);
        String query = ex.getRequestURI().getQuery();
        // A route may name its query string too ("/path?perm=x"); it wins over the plain path.
        Reply reply = query == null ? routes.get(path) : routes.getOrDefault(path + "?" + query, routes.get(path));
        Reply own = personal.get(ex.getRequestHeaders().getFirst("Authorization") + " " + path);
        if (own != null) {
            reply = own;
        }
        if (turns != null) {
            int n = asked.merge(path, 1, Integer::sum) - 1;
            reply = turns.get(Math.min(n, turns.size() - 1));
        }
        Responder mine = responder;
        Reply answer = mine == null ? null : mine.respond(ex.getRequestMethod(), path,
                ex.getRequestHeaders().getFirst("Authorization"), new String(body, StandardCharsets.UTF_8));
        if (answer != null) {
            reply = answer;
        }
        if (reply == null) {
            reply = new Reply(404, "{\"error\":\"nothing here\"}", 0, "application/json");
        }
        if (reply.status() == 0) {
            ex.close(); // no answer at all
            return;
        }
        if (reply.delayMs() > 0) {
            try {
                Thread.sleep(reply.delayMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        byte[] out = reply.body().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", reply.contentType());
        try {
            ex.sendResponseHeaders(reply.status(), out.length == 0 ? -1 : out.length);
            if (out.length > 0) {
                ex.getResponseBody().write(out);
            }
        } catch (IOException ignored) {
            // the client gave up (a timeout test): nothing to do
        } finally {
            ex.close();
        }
    }
}
