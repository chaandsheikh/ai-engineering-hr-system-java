package org.studyeasy.hrassistant.policy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Documents for the database tests and the evaluation: everything a reader may see, and everything they must not
 * (an old version, an HR-only guide, another company's handbook, a future version, a withdrawn one, a draft).
 * Nothing here touches the running assistant database: the tests start their own PostgreSQL.
 */
public class PolicyFixtures {

    public static final Path DOCS = Path.of("sample_docs");
    public static final int NORTHWIND = 1;
    public static final int BLUEBIRD = 4;
    public static final List<String> BOTH = List.of("London", "Berlin");

    public static final Map<String, Reader> READERS = Map.of(
            "maya", new Reader(NORTHWIND, "Northwind Analytics", "London", "Full-time", false),
            "leo", new Reader(NORTHWIND, "Northwind Analytics", "London", "Full-time", false),
            "jordan", new Reader(NORTHWIND, "Northwind Analytics", "London", "Full-time", false),
            "aisha", new Reader(NORTHWIND, "Northwind Analytics", "Berlin", "Part-time", false),
            "ravi", new Reader(NORTHWIND, "Northwind Analytics", "Bengaluru", "Full-time", false),
            "priya", new Reader(NORTHWIND, "Northwind Analytics", "London", "Full-time", true),
            "sam", new Reader(BLUEBIRD, "Bluebird Grocers", "Leeds", "Full-time", false));

    /** A reader may only ever see these. */
    public static Set<String> allowedFor(Reader reader) {
        Set<String> allowed = new java.util.HashSet<>();
        allowed.add(reader.companyId() == NORTHWIND ? "NW-HR-POL-001:3.0" : "BB-GUIDE:1.0");
        if (reader.hr()) {
            allowed.add("NW-INVESTIGATIONS:1.0");
        }
        return allowed;
    }

    private final JdbcClient jdbc;
    private final PolicyStore store;
    private final LocalEmbeddings embeddings;
    private final Map<String, float[]> vectors = new HashMap<>();

    public PolicyFixtures(JdbcClient jdbc, PolicyStore store, LocalEmbeddings embeddings) {
        this.jdbc = jdbc;
        this.store = store;
        this.embeddings = embeddings;
    }

    public void clear() {
        jdbc.sql("DELETE FROM policy_chunk").update();
        jdbc.sql("UPDATE policy_document SET superseded_by = NULL").update();
        jdbc.sql("DELETE FROM policy_document").update();
        jdbc.sql("DELETE FROM policy_audit").update();
    }

    /** What a document is made with. */
    public record Spec(String docKey, String version, int company, LocalDate start, LocalDate end, List<String> offices,
                       String audience) {
        public static Spec of(String docKey, String version) {
            return new Spec(docKey, version, NORTHWIND, LocalDate.of(2026, 1, 1), null, List.of(), "all");
        }

        public Spec company(int c) {
            return new Spec(docKey, version, c, start, end, offices, audience);
        }

        public Spec start(String date) {
            return new Spec(docKey, version, company, LocalDate.parse(date), end, offices, audience);
        }

        public Spec end(String date) {
            return new Spec(docKey, version, company, start, LocalDate.parse(date), offices, audience);
        }

        public Spec offices(List<String> o) {
            return new Spec(docKey, version, company, start, end, o, audience);
        }

        public Spec audience(String a) {
            return new Spec(docKey, version, company, start, end, offices, a);
        }
    }

    public static List<Chunk> cut(String name) throws java.io.IOException {
        return PolicyText.structureChunks(PolicyText.readMarkdown(Files.readString(DOCS.resolve(name), StandardCharsets.UTF_8)));
    }

    /** A ready document with these chunks, published when asked. */
    public PolicyDocument add(Spec spec, List<Chunk> chunks, boolean publish) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO policy_document (id, company_id, company_name, status, file_name, file_kind, sha256,
                    attempts, reindex, warnings, suggested, doc_key, title, version, effective_from, effective_to,
                    offices, contract_types, audience, embedding_model, uploaded_by, created_at, updated_at)
                VALUES (:id, :c, 'x', 'ready', :fn, 'md', :h, 0, false, ARRAY[]::text[], CAST('{}' AS jsonb), :key,
                    :key, :v, :s, :e, :o, ARRAY[]::text[], :a, :m, 27, :now, :now)
                """)
                .param("id", id).param("c", spec.company()).param("fn", spec.docKey() + ".md")
                .param("h", UUID.randomUUID().toString().replace("-", "")).param("key", spec.docKey())
                .param("v", spec.version()).param("s", spec.start()).param("e", spec.end())
                .param("o", spec.offices().toArray(String[]::new)).param("a", spec.audience())
                .param("m", LocalEmbeddings.MODEL_NAME).param("now", OffsetDateTime.now()).update();
        store.replaceChunks(id, withVectors(chunks), List.of(), Map.of());
        if (publish) {
            publish(id, spec);
        }
        return store.get(spec.company(), id).orElseThrow();
    }

    public PolicyDocument publish(UUID id, Spec spec) {
        return store.publish(spec.company(), id, 27, new PolicyStore.Details(spec.docKey(), spec.docKey(),
                spec.version(), spec.start(), spec.end(), spec.offices(), List.of(), spec.audience()));
    }

    public List<PolicyStore.NewChunk> withVectors(List<Chunk> chunks) {
        List<String> missing = chunks.stream().map(c -> c.path() + "\n" + c.text())
                .filter(t -> !vectors.containsKey(t)).distinct().toList();
        List<float[]> made = embeddings.embedDocuments(missing);
        for (int i = 0; i < missing.size(); i++) {
            vectors.put(missing.get(i), made.get(i));
        }
        List<PolicyStore.NewChunk> out = new ArrayList<>();
        for (Chunk c : chunks) {
            out.add(new PolicyStore.NewChunk(c, vectors.get(c.path() + "\n" + c.text())));
        }
        return out;
    }

    /** Everything the evaluation may see, and everything it must not. */
    public void loadCorpus() throws java.io.IOException {
        clear();
        List<Chunk> newer = cut("handbook_v3.0.md");
        List<Chunk> older = cut("handbook_v2.1.md");
        add(Spec.of("NW-HR-POL-001", "2.1").start("2025-01-01").offices(BOTH), older, true);
        add(Spec.of("NW-HR-POL-001", "3.0").offices(BOTH), newer, true);
        add(Spec.of("NW-HR-POL-001", "4.0").start("2099-01-01").offices(BOTH), older, true);
        add(Spec.of("NW-DRAFT", "1.0").offices(BOTH), older, false);
        PolicyDocument gone = add(Spec.of("NW-WITHDRAWN", "1.0").offices(BOTH), older, true);
        store.withdraw(NORTHWIND, gone.id(), 27);
        add(Spec.of("NW-EXPIRED", "1.0").start("2024-01-01").end("2025-12-31"), older, true);
        add(Spec.of("NW-INVESTIGATIONS", "1.0").audience("hr"), cut("northwind_hr_investigations_v1.0.md"), true);
        add(Spec.of("BB-GUIDE", "1.0").company(BLUEBIRD), cut("bluebird_handbook_v1.0.md"), true);
    }
}
