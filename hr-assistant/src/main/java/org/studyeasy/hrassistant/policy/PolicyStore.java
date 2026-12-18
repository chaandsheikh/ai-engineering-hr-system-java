package org.studyeasy.hrassistant.policy;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every SQL statement about policy documents. The one rule of who may read what is {@link #VISIBLE}: both
 * searches and the last check before Claude use it, so there is a single place to read it.
 */
@Repository
public class PolicyStore {

    /** The document is not in a state that allows this. The message is safe to show. */
    public static class Conflict extends RuntimeException {
        public Conflict(String message) {
            super(message);
        }
    }

    /** What the publisher confirmed. {@code companyId} must be their own company in Horilla. */
    public record Details(String docKey, String title, String version, LocalDate effectiveFrom, LocalDate effectiveTo,
                          List<String> offices, List<String> contractTypes, String audience) {}

    /** A chunk as read, from a search. */
    public record ChunkRow(long id, String section, String title, String path, String text, Integer page,
                           boolean suspicious, List<String> offices, UUID documentId, String docKey, String document,
                           String version) {}

    /** A chunk as written: with its vector. */
    public record NewChunk(Chunk chunk, float[] embedding) {}

    // Which chunks one reader may see today. A fact Horilla did not give is NULL here, and
    // "NULL = ANY(...)" is never true, so a missing office shows only documents for every office.
    static final String VISIBLE = """
            d.status = 'published'
            AND d.embedding_model = :model
            AND d.company_id = :company
            AND d.effective_from <= :today
            AND (d.effective_to IS NULL OR d.effective_to >= :today)
            AND (d.superseded_from IS NULL OR d.superseded_from > :today)
            AND (cardinality(d.offices) = 0 OR CAST(:office AS text) = ANY(d.offices))
            AND (cardinality(c.offices) = 0 OR CAST(:office AS text) = ANY(c.offices))
            AND (cardinality(d.contract_types) = 0 OR CAST(:contract AS text) = ANY(d.contract_types))
            AND (d.audience = 'all' OR :hr)
            """;
    private static final String FROM = "FROM policy_chunk c JOIN policy_document d ON d.id = c.document_id";
    private static final String COLUMNS = """
            c.id, c.section, c.title, c.path, c.text, c.page, c.suspicious, c.offices,
            d.id AS document_id, d.doc_key, d.title AS document, d.version""";

    private static final String BY_MEANING = "SELECT " + COLUMNS + " " + FROM + " WHERE " + VISIBLE
            + " ORDER BY c.embedding <=> CAST(:vector AS vector), c.id LIMIT :n";

    // plainto_tsquery asks for every word; a question rarely uses them all, so OR them and rank.
    private static final String BY_KEYWORD = "WITH q AS (SELECT CAST(NULLIF(replace(CAST(plainto_tsquery('english', :question)"
            + " AS text), ' & ', ' | '), '') AS tsquery) AS query) SELECT " + COLUMNS + " " + FROM + ", q WHERE " + VISIBLE
            + " AND c.search @@ q.query ORDER BY ts_rank_cd(c.search, q.query, 1) DESC, c.id LIMIT :n";

    private static final String STILL_VISIBLE = "SELECT c.id " + FROM + " WHERE " + VISIBLE + " AND c.id IN (:ids)";

    private final JdbcClient jdbc;
    private final tools.jackson.databind.json.JsonMapper json;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public PolicyStore(JdbcClient jdbc, tools.jackson.databind.json.JsonMapper json) {
        this(jdbc, json, Clock.systemUTC());
    }

    /** Tests give it a clock, so a new version can take over on its date. */
    public PolicyStore(JdbcClient jdbc, tools.jackson.databind.json.JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /** "Today" is the UTC date. */
    public LocalDate today() {
        return LocalDate.now(clock.withZone(ZoneOffset.UTC));
    }

    // ---- the two searches and the last check ------------------------------------------------------------

    private Map<String, Object> facts(Reader reader) {
        Map<String, Object> facts = new HashMap<>();
        facts.put("model", LocalEmbeddings.MODEL_NAME);
        facts.put("company", reader.companyId());
        facts.put("office", reader.office());
        facts.put("contract", reader.contract());
        facts.put("hr", reader.hr());
        facts.put("today", today());
        return facts;
    }

    public List<ChunkRow> byMeaning(Reader reader, float[] vector, int n) {
        Map<String, Object> params = facts(reader);
        params.put("vector", LocalEmbeddings.literal(vector));
        params.put("n", n);
        return jdbc.sql(BY_MEANING).params(params).query(PolicyStore::chunk).list();
    }

    public List<ChunkRow> byKeyword(Reader reader, String question, int n) {
        Map<String, Object> params = facts(reader);
        params.put("question", question);
        params.put("n", n);
        return jdbc.sql(BY_KEYWORD).params(params).query(PolicyStore::chunk).list();
    }

    public Set<Long> stillVisible(Reader reader, List<Long> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        Map<String, Object> params = facts(reader);
        params.put("ids", ids);
        return new HashSet<>(jdbc.sql(STILL_VISIBLE).params(params).query(Long.class).list());
    }

    private static ChunkRow chunk(ResultSet rs, int row) throws SQLException {
        int page = rs.getInt("page");
        Integer pageOrNull = rs.wasNull() ? null : page;
        return new ChunkRow(rs.getLong("id"), rs.getString("section"), rs.getString("title"), rs.getString("path"),
                rs.getString("text"), pageOrNull, rs.getBoolean("suspicious"), texts(rs, "offices"),
                rs.getObject("document_id", UUID.class), rs.getString("doc_key"), rs.getString("document"),
                rs.getString("version"));
    }

    private static List<String> texts(ResultSet rs, String column) throws SQLException {
        Array array = rs.getArray(column);
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }

    // ---- reading documents -----------------------------------------------------------------------------

    private static PolicyDocument document(ResultSet rs, int row) throws SQLException {
        return new PolicyDocument(rs.getObject("id", UUID.class), rs.getInt("company_id"), rs.getString("company_name"),
                rs.getString("status"), rs.getString("failure"), rs.getString("file_name"), rs.getString("file_kind"),
                rs.getString("sha256"), rs.getInt("attempts"), rs.getBoolean("reindex"), texts(rs, "warnings"),
                rs.getString("suggested"), rs.getString("doc_key"), rs.getString("title"), rs.getString("version"),
                rs.getObject("effective_from", LocalDate.class), rs.getObject("effective_to", LocalDate.class),
                texts(rs, "offices"), texts(rs, "contract_types"), rs.getString("audience"),
                rs.getObject("superseded_from", LocalDate.class), rs.getObject("superseded_by", UUID.class),
                rs.getString("embedding_model"), rs.getInt("uploaded_by"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("updated_at", OffsetDateTime.class));
    }

    /** What the publisher sees: "superseded" is a published version whose end date has come. */
    public String statusOf(PolicyDocument d) {
        if (d.status().equals("published") && d.supersededFrom() != null && !d.supersededFrom().isAfter(today())) {
            return "superseded";
        }
        return d.status();
    }

    public Optional<PolicyDocument> findSameFile(int companyId, String sha256) {
        return jdbc.sql("SELECT * FROM policy_document WHERE company_id = :c AND sha256 = :h")
                .param("c", companyId).param("h", sha256).query(PolicyStore::document).optional();
    }

    public List<PolicyDocument> list(int companyId) {
        return jdbc.sql("SELECT * FROM policy_document WHERE company_id = :c ORDER BY created_at DESC")
                .param("c", companyId).query(PolicyStore::document).list();
    }

    /** The document, or empty when it is missing or belongs to another company. */
    public Optional<PolicyDocument> get(int companyId, UUID id) {
        return jdbc.sql("SELECT * FROM policy_document WHERE id = :id AND company_id = :c")
                .param("id", id).param("c", companyId).query(PolicyStore::document).optional();
    }

    private Optional<PolicyDocument> lock(int companyId, UUID id) {
        return jdbc.sql("SELECT * FROM policy_document WHERE id = :id AND company_id = :c FOR UPDATE")
                .param("id", id).param("c", companyId).query(PolicyStore::document).optional();
    }

    public List<Map<String, Object>> sectionsOf(UUID id) {
        return jdbc.sql("SELECT section, title, page, offices FROM policy_chunk WHERE document_id = :id ORDER BY position")
                .param("id", id).query((rs, n) -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("section", rs.getString("section"));
                    m.put("title", rs.getString("title"));
                    int page = rs.getInt("page");
                    m.put("page", rs.wasNull() ? null : page);
                    m.put("offices", texts(rs, "offices"));
                    return m;
                }).list();
    }

    public List<Map<String, Object>> auditOf(UUID id) {
        return jdbc.sql("SELECT at, horilla_employee_id, action FROM policy_audit WHERE document_id = :id ORDER BY id")
                .param("id", id).query((rs, n) -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("at", rs.getObject("at", OffsetDateTime.class).toString());
                    m.put("employee", rs.getInt("horilla_employee_id"));
                    m.put("action", rs.getString("action"));
                    return m;
                }).list();
    }

    // ---- writing ---------------------------------------------------------------------------------------

    private void audit(int employeeId, String action, PolicyDocument d) {
        String label = d.title() != null && !d.title().isEmpty() ? d.title() + " v" + d.version() : d.fileName();
        jdbc.sql("INSERT INTO policy_audit (at, horilla_employee_id, action, document_id, company_id, document) "
                + "VALUES (:at, :e, :a, :d, :c, :label)")
                .param("at", OffsetDateTime.now(clock)).param("e", employeeId).param("a", action)
                .param("d", d.id()).param("c", d.companyId()).param("label", label).update();
    }

    /** A new upload: the row and its audit entry, in one transaction. False when the same file is already there. */
    @Transactional
    public boolean addUpload(PolicyDocument d, int employeeId) {
        int added = jdbc.sql("""
                INSERT INTO policy_document (id, company_id, company_name, status, file_name, file_kind, sha256,
                    attempts, reindex, warnings, suggested, offices, contract_types, audience, uploaded_by,
                    created_at, updated_at)
                VALUES (:id, :c, :cn, 'processing', :fn, :fk, :h, 0, false, ARRAY[]::text[], CAST('{}' AS jsonb),
                    ARRAY[]::text[], ARRAY[]::text[], 'all', :u, :now, :now)
                ON CONFLICT (company_id, sha256) DO NOTHING
                """)
                .param("id", d.id()).param("c", d.companyId()).param("cn", d.companyName())
                .param("fn", d.fileName()).param("fk", d.fileKind()).param("h", d.sha256())
                .param("u", d.uploadedBy()).param("now", OffsetDateTime.now(clock)).update();
        if (added == 0) {
            return false;
        }
        audit(employeeId, "uploaded", d);
        return true;
    }

    /**
     * Confirm the details and make the document searchable. The version with the latest start date wins;
     * older ones stop on that date, in this same transaction. Publishing an older version later never brings
     * it back.
     */
    @Transactional
    public PolicyDocument publish(int companyId, UUID id, int employeeId, Details details) {
        PolicyDocument d = lock(companyId, id).orElseThrow(() -> new NotFound());
        if (!List.of("ready", "withdrawn").contains(d.status())) {
            throw new Conflict("This document is " + statusOf(d) + ", so it can't be published.");
        }
        if (!LocalEmbeddings.MODEL_NAME.equals(d.embeddingModel())) {
            throw new Conflict("This document was indexed with another model. Please reindex it first.");
        }
        // One publisher at a time per document key, so two versions can't both stay current.
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", d.companyId() + ":" + details.docKey()).query().listOfRows();
        List<PolicyDocument> published = publishedOf(d.companyId(), details.docKey(), d.id());
        if (published.stream().anyMatch(o -> details.version().equals(o.version()))) {
            throw new Conflict("Version " + details.version() + " of this document is already published.");
        }
        LocalDate supersededFrom = null;
        UUID supersededBy = null;
        for (PolicyDocument other : published) {
            if (!other.effectiveFrom().isAfter(details.effectiveFrom())) {
                if (other.supersededFrom() == null || other.supersededFrom().isAfter(details.effectiveFrom())) {
                    jdbc.sql("UPDATE policy_document SET superseded_from = :f, superseded_by = :by, updated_at = :now "
                            + "WHERE id = :id").param("f", details.effectiveFrom()).param("by", d.id())
                            .param("now", OffsetDateTime.now(clock)).param("id", other.id()).update();
                    audit(employeeId, "superseded", other);
                }
            } else if (supersededFrom == null || other.effectiveFrom().isBefore(supersededFrom)) {
                supersededFrom = other.effectiveFrom();
                supersededBy = other.id();
            }
        }
        jdbc.sql("""
                UPDATE policy_document SET doc_key = :key, title = :title, version = :version,
                    effective_from = :from, effective_to = :to, offices = :offices, contract_types = :types,
                    audience = :audience, status = 'published', superseded_from = :sf, superseded_by = :sb,
                    updated_at = :now
                WHERE id = :id
                """)
                .param("key", details.docKey()).param("title", details.title()).param("version", details.version())
                .param("from", details.effectiveFrom()).param("to", details.effectiveTo())
                .param("offices", details.offices().toArray(String[]::new))
                .param("types", details.contractTypes().toArray(String[]::new))
                .param("audience", details.audience()).param("sf", supersededFrom).param("sb", supersededBy)
                .param("now", OffsetDateTime.now(clock)).param("id", d.id()).update();
        PolicyDocument fresh = get(companyId, id).orElseThrow();
        audit(employeeId, "published", fresh);
        return fresh;
    }

    private List<PolicyDocument> publishedOf(int companyId, String docKey, UUID but) {
        return jdbc.sql("SELECT * FROM policy_document WHERE company_id = :c AND doc_key = :k "
                + "AND status = 'published' AND id <> :id")
                .param("c", companyId).param("k", docKey).param("id", but).query(PolicyStore::document).list();
    }

    /** Withdrawing a version that has not started yet must not end the one it would replace. */
    private void releaseFuture(PolicyDocument d) {
        if (!d.status().equals("published") || !d.effectiveFrom().isAfter(today())) {
            return;
        }
        List<PolicyDocument> rest = publishedOf(d.companyId(), d.docKey(), d.id());
        for (PolicyDocument old : rest) {
            if (!d.id().equals(old.supersededBy())) {
                continue;
            }
            PolicyDocument successor = rest.stream().filter(o -> o.effectiveFrom().isAfter(old.effectiveFrom()))
                    .min(java.util.Comparator.comparing(PolicyDocument::effectiveFrom)).orElse(null);
            jdbc.sql("UPDATE policy_document SET superseded_from = :f, superseded_by = :by WHERE id = :id")
                    .param("f", successor == null ? null : successor.effectiveFrom())
                    .param("by", successor == null ? null : successor.id()).param("id", old.id()).update();
        }
    }

    @Transactional
    public PolicyDocument withdraw(int companyId, UUID id, int employeeId) {
        PolicyDocument d = lock(companyId, id).orElseThrow(() -> new NotFound());
        if (!d.status().equals("published")) {
            throw new Conflict("This document is " + statusOf(d) + ", so it can't be withdrawn.");
        }
        releaseFuture(d);
        jdbc.sql("UPDATE policy_document SET status = 'withdrawn', updated_at = :now WHERE id = :id")
                .param("now", OffsetDateTime.now(clock)).param("id", id).update();
        PolicyDocument fresh = get(companyId, id).orElseThrow();
        audit(employeeId, "withdrawn", fresh);
        return fresh;
    }

    /** Deletes the document, its chunks and (by the caller) its file; the audit trail stays. Returns the document. */
    @Transactional
    public PolicyDocument remove(int companyId, UUID id, int employeeId) {
        PolicyDocument d = lock(companyId, id).orElseThrow(() -> new NotFound());
        releaseFuture(d);
        audit(employeeId, "deleted", d);
        jdbc.sql("DELETE FROM policy_document WHERE id = :id").param("id", id).update();
        return d;
    }

    @Transactional
    public PolicyDocument reindex(int companyId, UUID id, int employeeId) {
        PolicyDocument d = lock(companyId, id).orElseThrow(() -> new NotFound());
        if (d.status().equals("processing")) {
            throw new Conflict("This document is still being processed.");
        }
        jdbc.sql("UPDATE policy_document SET status = CASE WHEN status = 'failed' THEN 'processing' ELSE status END, "
                + "reindex = true, attempts = 0, failure = NULL, updated_at = :now WHERE id = :id")
                .param("now", OffsetDateTime.now(clock)).param("id", id).update();
        PolicyDocument fresh = get(companyId, id).orElseThrow();
        audit(employeeId, "reindexed", fresh);
        return fresh;
    }

    // ---- the worker's side ---------------------------------------------------------------------------------

    /**
     * Swaps a document's chunks in one transaction, so a search sees all old or all new ones.
     * False when the document was deleted meanwhile.
     */
    @Transactional
    public boolean replaceChunks(UUID id, List<NewChunk> chunks, List<String> warnings, Map<String, Object> suggested) {
        boolean there = jdbc.sql("SELECT id FROM policy_document WHERE id = :id FOR UPDATE").param("id", id)
                .query(UUID.class).optional().isPresent();
        if (!there) {
            return false;
        }
        jdbc.sql("DELETE FROM policy_chunk WHERE document_id = :id").param("id", id).update();
        int position = 0;
        for (NewChunk n : chunks) {
            Chunk c = n.chunk();
            jdbc.sql("""
                    INSERT INTO policy_chunk (document_id, position, section, title, path, text, page, offices,
                        suspicious, embedding)
                    VALUES (:d, :pos, :section, :title, :path, :text, :page, :offices, :s, CAST(:v AS vector))
                    """)
                    .param("d", id).param("pos", position++).param("section", c.section()).param("title", c.title())
                    .param("path", c.path()).param("text", c.text()).param("page", c.page())
                    .param("offices", c.offices().toArray(String[]::new)).param("s", c.suspicious())
                    .param("v", LocalEmbeddings.literal(n.embedding())).update();
        }
        jdbc.sql("""
                UPDATE policy_document SET warnings = :w, suggested = CAST(:sug AS jsonb), embedding_model = :model,
                    failure = NULL, attempts = 0, reindex = false,
                    status = CASE WHEN status = 'processing' THEN 'ready' ELSE status END, updated_at = :now
                WHERE id = :id
                """)
                .param("w", warnings.toArray(String[]::new)).param("sug", json.writeValueAsString(suggested))
                .param("model", LocalEmbeddings.MODEL_NAME).param("now", OffsetDateTime.now(clock)).param("id", id)
                .update();
        return true;
    }

    /**
     * The oldest upload still processing, or a document waiting to be reindexed, with one more attempt counted.
     * After three tries it is marked failed instead, and the next one is looked at.
     */
    @Transactional
    public Optional<PolicyDocument> claimNext() {
        while (true) {
            Optional<PolicyDocument> next = jdbc.sql("SELECT * FROM policy_document WHERE status = 'processing' "
                    + "OR reindex ORDER BY updated_at LIMIT 1 FOR UPDATE SKIP LOCKED").query(PolicyStore::document)
                    .optional();
            if (next.isEmpty()) {
                return next;
            }
            PolicyDocument d = next.get();
            if (d.attempts() >= 3) {
                fail(d.id(), "Processing was interrupted too many times.");
                continue;
            }
            jdbc.sql("UPDATE policy_document SET attempts = attempts + 1 WHERE id = :id").param("id", d.id()).update();
            return next;
        }
    }

    /** A failed reindex keeps the chunks that were already there. */
    @Transactional
    public void fail(UUID id, String reason) {
        jdbc.sql("""
                UPDATE policy_document SET status = CASE WHEN status = 'processing' THEN 'failed' ELSE status END,
                    reindex = false, attempts = 0, failure = :reason, updated_at = :now WHERE id = :id
                """).param("reason", reason).param("now", OffsetDateTime.now(clock)).param("id", id).update();
    }

    public List<UUID> allIds() {
        return jdbc.sql("SELECT id FROM policy_document").query(UUID.class).list();
    }

    /** Raised when the document does not exist for this company. */
    public static class NotFound extends RuntimeException {
        public NotFound() {
            super("That document does not exist.");
        }
    }
}
