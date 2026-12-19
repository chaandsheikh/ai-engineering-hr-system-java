package org.studyeasy.hrassistant.actions;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The action ledger and the audit, in ai_assistant_db. Every query names the thread or the verified employee id,
 * and each statement commits on its own (never inside a transaction around a graph run). A status only moves
 * forward through a conditional UPDATE, so two clicks, two tabs or two processes can never both win the same step.
 */
@Repository
public class ActionStore {

    public static final List<String> LIVE = List.of("open", "confirmed", "sending");

    private final JdbcClient jdbc;

    public ActionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The extra columns of an audit row. Never message text and never a token. */
    public static final class Fields {
        String answer;
        String argsHash;
        UUID cardId;
        String card;
        Integer horillaStatus;
        Integer horillaRequestId;
        String detail;

        public static Fields none() {
            return new Fields();
        }

        public Fields answer(String v) {
            answer = v;
            return this;
        }

        public Fields hash(String v) {
            argsHash = v;
            return this;
        }

        public Fields cardId(UUID v) {
            cardId = v;
            return this;
        }

        public Fields card(String v) {
            card = v;
            return this;
        }

        public Fields horillaStatus(Integer v) {
            horillaStatus = v;
            return this;
        }

        public Fields request(Integer v) {
            horillaRequestId = v;
            return this;
        }

        public Fields detail(String v) {
            detail = v;
            return this;
        }
    }

    static OffsetDateTime at(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    /**
     * Appends one step. A step that a re-run node repeats has a fixed {@code key} and counts once; steps that may
     * rightly happen many times (refusals) pass no key and get a new one each time.
     */
    public void audit(ActionRow row, String step, String key, Integer actor, Fields f, Instant now) {
        String eventKey = row.threadId() + ":" + (key != null ? key : step + ":" + UUID.randomUUID());
        jdbc.sql("INSERT INTO action_audit (at, thread_id, kind, actor_employee_id, step, answer, args_hash, card_id, card,"
                        + " horilla_status, horilla_request_id, detail, event_key) VALUES (:at, :thread, :kind, :actor, :step,"
                        + " :answer, :hash, :cardId, :card, :hstatus, :hrequest, :detail, :key) ON CONFLICT DO NOTHING")
                .param("at", at(now)).param("thread", row.threadId()).param("kind", row.kind())
                .param("actor", actor != null ? actor : row.actor()).param("step", step).param("answer", f.answer)
                .param("hash", f.argsHash).param("cardId", f.cardId).param("card", f.card)
                .param("hstatus", f.horillaStatus).param("hrequest", f.horillaRequestId).param("detail", f.detail)
                .param("key", eventKey).update();
    }

    /** Inserts a new thread. False when a live manager card for that request already exists (opened in another tab). */
    public boolean add(ActionRow row, Instant now) {
        return jdbc.sql("INSERT INTO action_request (thread_id, kind, actor_employee_id, horilla_request_id, args,"
                        + " args_hash, status, request_key, created_at, updated_at) VALUES (:id, :kind, :actor, :request,"
                        + " :args, :hash, :status, :key, :now, :now) ON CONFLICT DO NOTHING")
                .param("id", row.threadId()).param("kind", row.kind()).param("actor", row.actor())
                .param("request", row.horillaRequestId()).param("args", row.args()).param("hash", row.argsHash())
                .param("status", row.status()).param("key", row.requestKey()).param("now", at(now)).update() == 1;
    }

    public Optional<ActionRow> get(UUID threadId) {
        return jdbc.sql("SELECT * FROM action_request WHERE thread_id = :id").param("id", threadId)
                .query(ActionStore::row).optional();
    }

    /** Sets columns (names from our own code, never from a person); with {@code when}, only if the status is one of those. */
    public boolean change(UUID threadId, List<String> when, Map<String, Object> columns, Instant now) {
        StringBuilder sql = new StringBuilder("UPDATE action_request SET updated_at = :now");
        Map<String, Object> params = new LinkedHashMap<>();
        columns.forEach((name, value) -> {
            sql.append(", ").append(name).append(" = :").append(name);
            params.put(name, value instanceof Instant i ? at(i) : value);
        });
        sql.append(" WHERE thread_id = :thread");
        if (when != null) {
            sql.append(" AND status IN (:when)");
            params.put("when", when);
        }
        params.put("now", at(now));
        params.put("thread", threadId);
        return jdbc.sql(sql.toString()).params(params).update() == 1;
    }

    public boolean change(UUID threadId, Map<String, Object> columns, Instant now) {
        return change(threadId, null, columns, now);
    }

    /** The one statement a yes must win: this card, these details, still open, not expired. */
    public boolean claim(UUID threadId, UUID cardId, String argsHash, Instant now) {
        return jdbc.sql("UPDATE action_request SET status = 'confirmed', updated_at = :now WHERE thread_id = :thread"
                        + " AND status = 'open' AND card_id = :card AND args_hash = :hash AND card_expires_at > :now")
                .param("now", at(now)).param("thread", threadId).param("card", cardId).param("hash", argsHash)
                .update() == 1;
    }

    /**
     * Only one run of a thread's graph at a time, across processes. A lease that was never given back (the process
     * died) runs out by itself.
     */
    public boolean lease(UUID threadId, Instant now, double seconds) {
        return jdbc.sql("UPDATE action_request SET lease_until = :until WHERE thread_id = :thread"
                        + " AND (lease_until IS NULL OR lease_until < :now)")
                .param("until", at(now.plusMillis((long) (seconds * 1000)))).param("now", at(now))
                .param("thread", threadId).update() == 1;
    }

    public void giveBack(UUID threadId) {
        jdbc.sql("UPDATE action_request SET lease_until = NULL WHERE thread_id = :thread").param("thread", threadId)
                .update();
    }

    public List<ActionRow> rows(int actor, List<String> kinds, List<String> statuses) {
        return jdbc.sql("SELECT * FROM action_request WHERE actor_employee_id = :actor AND kind IN (:kinds)"
                        + " AND status IN (:statuses) ORDER BY created_at, thread_id")
                .param("actor", actor).param("kinds", kinds).param("statuses", statuses).query(ActionStore::row).list();
    }

    /** The employee's own request threads still waiting for a decision on this Horilla id. */
    public List<ActionRow> waitingFor(int requestId) {
        return jdbc.sql("SELECT * FROM action_request WHERE kind = 'request' AND status = 'waiting'"
                        + " AND horilla_request_id = :id").param("id", requestId).query(ActionStore::row).list();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static ActionRow row(ResultSet rs, int n) throws SQLException {
        int request = rs.getInt("horilla_request_id");
        Integer horilla = rs.wasNull() ? null : request;
        return new ActionRow(rs.getObject("thread_id", UUID.class), rs.getString("kind"), rs.getInt("actor_employee_id"),
                horilla, rs.getString("args"), rs.getString("args_hash"), rs.getObject("card_id", UUID.class),
                rs.getString("card"), instant(rs, "card_expires_at"), rs.getString("status"),
                rs.getObject("request_key", UUID.class), instant(rs, "lease_until"));
    }

    /** A new row for a thread, still without a card. */
    public static ActionRow newRow(String kind, int actor, Integer horillaRequestId) {
        return new ActionRow(UUID.randomUUID(), kind, actor, horillaRequestId, "{}", "", null, null, null, "open",
                UUID.randomUUID(), null);
    }

    /** Tests: the audit of one thread, steps in order, as "step" or "step:answer". */
    public List<String> auditSteps(UUID threadId) {
        List<String> out = new ArrayList<>();
        jdbc.sql("SELECT step, answer FROM action_audit WHERE thread_id = :id ORDER BY id").param("id", threadId)
                .query((rs, n) -> rs.getString("step") + (rs.getString("answer") == null ? "" : ":" + rs.getString("answer")))
                .list().forEach(out::add);
        return out;
    }
}
