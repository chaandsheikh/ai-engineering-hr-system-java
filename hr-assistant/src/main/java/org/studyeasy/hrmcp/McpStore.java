package org.studyeasy.hrmcp;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the MCP sign-in keeps, in the assistant's own database (never horilla_db), migration V6:
 * registered clients, requests waiting for the click, one-time codes, sign-ins (our token as a hash, the person's Horilla
 * token encrypted) and the audit of tool calls. A code and a request are "taken": the one DELETE that removes the row
 * decides who got it, so two callers racing for the same code cannot both win.
 */
@Component
public class McpStore {

    public record AuditLine(Instant at, Integer employeeId, String userName, String clientId, String tool,
                            String outcome, int ms) {
        public String text() {
            return (userName == null ? "unknown" : userName) + " / " + tool + " / " + outcome;
        }
    }

    private final JdbcClient jdbc;
    private final Sealer sealer;
    private final JsonMapper json;
    private final Clock clock;

    public McpStore(JdbcClient jdbc, Sealer sealer, JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.sealer = sealer;
        this.json = json;
        this.clock = clock;
    }

    private long now() {
        return clock.instant().getEpochSecond();
    }

    // Clients ----------------------------------------------------------------------------------------------------------

    public Optional<JsonNode> client(String clientId) {
        return jdbc.sql("select info from mcp_client where client_id = ?").param(clientId).query(String.class)
                .optional().map(json::readTree);
    }

    public int clientCount() {
        return jdbc.sql("select count(*) from mcp_client").query(Integer.class).single();
    }

    /** A client that signs in is still in use: its row is kept for another 30 days (Claude Code keeps its client id). */
    public void touchClient(String clientId) {
        jdbc.sql("update mcp_client set created_at = ? where client_id = ?").params(now(), clientId).update();
    }

    public void saveClient(String clientId, JsonNode info) {
        jdbc.sql("insert into mcp_client (client_id, info, created_at) values (?, ?, ?)")
                .params(clientId, json.writeValueAsString(info), now()).update();
    }

    // Requests and codes -----------------------------------------------------------------------------------------------

    public void savePending(String id, JsonNode data, long expiresAt) {
        jdbc.sql("insert into mcp_pending (id, data, expires_at) values (?, ?, ?)")
                .params(id, json.writeValueAsString(data), expiresAt).update();
    }

    public Optional<JsonNode> peekPending(String id) {
        return jdbc.sql("select data from mcp_pending where id = ? and expires_at > ?").params(id, now())
                .query(String.class).optional().map(json::readTree);
    }

    public Optional<JsonNode> takePending(String id) {
        Optional<String> row = jdbc.sql("select data from mcp_pending where id = ? and expires_at > ?")
                .params(id, now()).query(String.class).optional();
        int removed = jdbc.sql("delete from mcp_pending where id = ?").param(id).update();
        return row.filter(r -> removed == 1).map(json::readTree);
    }

    public void saveCode(String code, JsonNode data, long expiresAt) {
        jdbc.sql("insert into mcp_code (code_hash, data, expires_at) values (?, ?, ?)")
                .params(Sealer.digest(code), sealer.seal(json.writeValueAsString(data)), expiresAt).update();
    }

    /** The code's data, once: whoever deletes the row gets it, even when two token requests race. */
    public Optional<JsonNode> takeCode(String code) {
        String hash = Sealer.digest(code);
        Optional<String> row = jdbc.sql("select data from mcp_code where code_hash = ? and expires_at > ?")
                .params(hash, now()).query(String.class).optional();
        int removed = jdbc.sql("delete from mcp_code where code_hash = ?").param(hash).update();
        return row.filter(r -> removed == 1).map(sealer::open).map(json::readTree);
    }

    // Sign-ins ---------------------------------------------------------------------------------------------------------

    public void saveToken(String token, McpSession s) {
        String secret = json.writeValueAsString(
                java.util.Map.of("name", s.name(), "role", s.role(), "horilla_token", s.horillaToken()));
        jdbc.sql("insert into mcp_token (token_hash, client_id, employee_id, data, resource, scopes, expires_at, revoked)"
                        + " values (?, ?, ?, ?, ?, ?, ?, false)")
                .params(Sealer.digest(token), s.clientId(), s.employeeId(), sealer.seal(secret), s.resource(),
                        String.join(" ", s.scopes()), s.expiresAt()).update();
    }

    private record TokenRow(String clientId, int employeeId, String data, String resource, String scopes,
                            long expiresAt, boolean revoked) {}

    /** The sign-in this token belongs to, or empty when it is unknown, expired, revoked or cannot be read. */
    public Optional<McpSession> session(String token) {
        return jdbc.sql("select client_id, employee_id, data, resource, scopes, expires_at, revoked from mcp_token"
                        + " where token_hash = ?").param(Sealer.digest(token))
                .query((rs, n) -> new TokenRow(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getLong(6), rs.getBoolean(7)))
                .optional().filter(r -> !r.revoked() && r.expiresAt() > now()).flatMap(r -> {
                    String opened = sealer.open(r.data());
                    if (opened == null) {
                        return Optional.empty();
                    }
                    JsonNode secret = json.readTree(opened);
                    return Optional.of(new McpSession(r.clientId(), r.employeeId(), secret.path("name").asString(""),
                            secret.path("role").asString(""), secret.path("horilla_token").asString(""),
                            r.resource(), List.of(r.scopes().split(" ")), r.expiresAt()));
                });
    }

    /** Ends one sign-in, only if it belongs to this client. The person's Horilla token is wiped from the row at once. */
    public void revoke(String token, String clientId) {
        jdbc.sql("update mcp_token set revoked = true, data = '' where token_hash = ? and client_id = ?")
                .params(Sealer.digest(token), clientId).update();
    }

    /** Horilla logout: every live sign-in of this person ends. Returns how many. */
    public int revokeEmployee(int employeeId) {
        return jdbc.sql("update mcp_token set revoked = true, data = '' where employee_id = ? and revoked = false and expires_at > ?")
                .params(employeeId, now()).update();
    }

    // Audit and clean-up -----------------------------------------------------------------------------------------------

    public void addAudit(AuditLine line) {
        jdbc.sql("insert into mcp_audit (at, employee_id, user_name, client_id, tool, outcome, ms) values (?, ?, ?, ?, ?, ?, ?)")
                .params(java.sql.Timestamp.from(line.at()), line.employeeId(), line.userName(), line.clientId(),
                        line.tool(), line.outcome(), line.ms()).update();
    }

    public List<AuditLine> recentAudit(int limit) {
        List<AuditLine> rows = jdbc.sql("select at, employee_id, user_name, client_id, tool, outcome, ms from mcp_audit"
                        + " order by id desc limit " + limit)
                .query((rs, n) -> new AuditLine(rs.getTimestamp(1).toInstant(), (Integer) rs.getObject(2),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7))).list();
        return rows.reversed();
    }

    /** Expired requests, codes and sign-ins, and clients that did not register or sign in for 30 days, go. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 600_000)
    public void purge() {
        long now = now();
        jdbc.sql("delete from mcp_pending where expires_at <= ?").param(now).update();
        jdbc.sql("delete from mcp_code where expires_at <= ?").param(now).update();
        jdbc.sql("delete from mcp_token where expires_at <= ?").param(now).update();
        jdbc.sql("delete from mcp_client where created_at <= ?").param(now - 30L * 24 * 3600).update();
    }
}
