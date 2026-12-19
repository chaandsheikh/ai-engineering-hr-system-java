package org.studyeasy.hrassistant.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.studyeasy.hrassistant.policy.PolicyFixtures.Spec;
import org.studyeasy.hrassistant.policy.PolicyStore.ChunkRow;
import org.studyeasy.hrassistant.support.MutableClock;
import org.studyeasy.hrassistant.support.PgApiTest;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Who sees what, versions, publishing and the worker, on a real pgvector database with the real models. */
@Tag("pgvector")
class PolicyDatabaseTest extends PgApiTest {

    @Autowired
    PolicyStore store;
    @Autowired
    PolicySearch search;
    @Autowired
    PolicyWorker worker;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    JsonMapper mapper;
    @Autowired
    MutableClock clock;
    @Value("${assistant.policy.files-dir}")
    String filesDir;

    PolicyFixtures fixtures;

    static final Reader MAYA = PolicyFixtures.READERS.get("maya");

    @BeforeEach
    void clean() {
        clock.real();
        fixtures = new PolicyFixtures(jdbc, store, search.embeddings());
        fixtures.clear();
    }

    /** The documents (key:version) any of the two searches shows this reader for a question. */
    Set<String> seen(Reader reader, String question) {
        Set<String> keys = new HashSet<>();
        float[] vector = search.embeddings().embedQuery(question);
        for (ChunkRow r : store.byMeaning(reader, vector, 50)) {
            keys.add(r.docKey() + ":" + r.version());
        }
        for (ChunkRow r : store.byKeyword(reader, question, 50)) {
            keys.add(r.docKey() + ":" + r.version());
        }
        return keys;
    }

    Set<String> seen(Reader reader) {
        return seen(reader, "How long is maternity leave? Annual leave carry over and leave days");
    }

    static List<Chunk> small() {
        return List.of(new Chunk("Maternity leave is 18 weeks.", "1. Leave > 1.1 Maternity", "Maternity", "1.1", 1,
                List.of(), false));
    }

    @Test
    void theMigrationKeepsConversationsAndTheRoleStaysSmall() {
        var role = jdbc.sql("SELECT rolsuper, rolcreatedb, rolcreaterole FROM pg_roles WHERE rolname = 'ai_assistant'")
                .query((rs, n) -> List.of(rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3))).single();
        assertThat(role).containsExactly(false, false, false);
        assertThat(jdbc.sql("SELECT count(*) FROM flyway_schema_history WHERE success").query(Integer.class).single())
                .isEqualTo(6); // V1 conversations, V2 policies, V3 chat memory, V4 actions, V5 action guards, V6 MCP
    }

    @ParameterizedTest
    @ValueSource(strings = {"maya", "leo", "jordan", "aisha", "ravi", "priya", "sam"})
    void nobodyEverSeesAnOldDraftOrForbiddenDocument(String who) throws Exception {
        fixtures.loadCorpus();
        Reader reader = PolicyFixtures.READERS.get(who);
        List<Map<String, Object>> questions = mapper.readValue(
                Files.readString(Path.of("src/test/resources/rag/questions.json")), new TypeReference<>() {});
        for (Map<String, Object> q : questions) {
            assertThat(PolicyFixtures.allowedFor(reader)).containsAll(seen(reader, (String) q.get("text")));
        }
    }

    @Test
    void everybodySeesTheirOwn() throws Exception {
        fixtures.loadCorpus();
        assertThat(seen(PolicyFixtures.READERS.get("maya"))).containsExactly("NW-HR-POL-001:3.0");
        assertThat(seen(PolicyFixtures.READERS.get("sam"))).containsExactly("BB-GUIDE:1.0");
        assertThat(seen(PolicyFixtures.READERS.get("priya"), "suspension")).contains("NW-INVESTIGATIONS:1.0");
        assertThat(seen(PolicyFixtures.READERS.get("ravi"))).isEmpty();
    }

    @Test
    void officeRulesInsideOneDocument() throws Exception {
        fixtures.loadCorpus();
        Set<String> london = sections("maya");
        Set<String> berlin = sections("aisha");
        assertThat(london).contains("4.3.2").doesNotContain("4.3.3");
        assertThat(berlin).contains("4.3.3").doesNotContain("4.3.2");
    }

    private Set<String> sections(String who) {
        Set<String> out = new HashSet<>();
        search.retrieve(PolicyFixtures.READERS.get(who), "annual leave carry over deadline")
                .forEach(h -> out.add(h.section()));
        return out;
    }

    @Test
    void aMissingFactShowsNothingThatDependsOnIt() {
        fixtures.add(Spec.of("OFFICE", "1").offices(List.of("London")), small(), true);
        PolicyDocument part = fixtures.add(Spec.of("CONTRACT", "1"), small(), false);
        jdbc.sql("UPDATE policy_document SET contract_types = ARRAY['Part-time'] WHERE id = :id").param("id", part.id())
                .update();
        fixtures.publish(part.id(), Spec.of("CONTRACT", "1"));
        jdbc.sql("UPDATE policy_document SET contract_types = ARRAY['Part-time'] WHERE id = :id").param("id", part.id())
                .update();
        fixtures.add(Spec.of("EVERYONE", "1"), small(), true);
        Set<String> everyone = Set.of("EVERYONE:1");
        assertThat(seen(new Reader(1, "x", null, null, false))).isEqualTo(everyone);
        assertThat(seen(new Reader(1, "x", "London", null, false))).containsExactlyInAnyOrder("EVERYONE:1", "OFFICE:1");
        assertThat(seen(new Reader(1, "x", null, "Part-time", false))).containsExactlyInAnyOrder("EVERYONE:1", "CONTRACT:1");
        assertThat(seen(new Reader(null, "", null, null, false))).isEmpty();
        assertThat(seen(new Reader(4, "x", "London", null, false))).isEmpty();
    }

    @Test
    void anotherEmbeddingModelIsNeverMixedIn() {
        PolicyDocument d = fixtures.add(Spec.of("NW-HR-POL-001", "3.0"), small(), true);
        jdbc.sql("UPDATE policy_document SET embedding_model = 'another-model' WHERE id = :id").param("id", d.id()).update();
        assertThat(seen(MAYA)).isEmpty();
    }

    @Test
    void aDocumentWithdrawnWhileRankingIsNotReturned() {
        PolicyDocument d = fixtures.add(Spec.of("NW-HR-POL-001", "3.0"), small(), true);
        Reranker withdrawing = new Reranker(1, Path.of("unused")) {
            @Override
            public List<Double> scores(String question, List<String> passages) {
                jdbc.sql("UPDATE policy_document SET status = 'withdrawn' WHERE id = :id").param("id", d.id()).update();
                return passages.stream().map(p -> 1.0).toList();
            }
        };
        PolicySettings settings = new PolicySettings("x", "x", 1, false, 1, -99, 5, false, 64, 60);
        PolicySearch racing = new PolicySearch(store, null, settings, search.embeddings(), withdrawing);
        assertThat(racing.retrieve(MAYA, "maternity")).isEmpty();
    }

    // ---- versions ---------------------------------------------------------------------------------------

    @Test
    void aNewVersionTakesOverOnItsDateAndAnOldOneNeverComesBack() {
        clock.on("2026-06-01");
        fixtures.add(Spec.of("NW-HR-POL-001", "3.0").start("2026-01-01"), small(), true);
        fixtures.add(Spec.of("NW-HR-POL-001", "4.0").start("2026-07-01"), small(), true);
        assertThat(versionsOn("2026-06-30")).containsExactly("3.0");
        assertThat(versionsOn("2026-07-01")).containsExactly("4.0");
        // v2.1 also calls itself "Approved, current", and is published last.
        fixtures.add(Spec.of("NW-HR-POL-001", "2.1").start("2025-01-01"), small(), true);
        assertThat(versionsOn("2026-07-01")).containsExactly("4.0");
        assertThat(versionsOn("2025-06-01")).containsExactly("2.1");
        assertThatThrownBy(() -> fixtures.add(Spec.of("NW-HR-POL-001", "4.0").start("2026-08-01"), small(), true))
                .isInstanceOf(PolicyStore.Conflict.class);
    }

    private Set<String> versionsOn(String day) {
        clock.on(day);
        Set<String> versions = new HashSet<>();
        seen(MAYA).forEach(k -> versions.add(k.substring(k.indexOf(':') + 1)));
        return versions;
    }

    @Test
    void withdrawingAFutureVersionLeavesTheCurrentOne() {
        fixtures.add(Spec.of("NW-HR-POL-001", "3.0"), small(), true);
        PolicyDocument future = fixtures.add(Spec.of("NW-HR-POL-001", "4.0").start("2099-01-01"), small(), true);
        store.withdraw(PolicyFixtures.NORTHWIND, future.id(), 27);
        List<Object> superseded = jdbc.sql("SELECT superseded_from FROM policy_document WHERE version = '3.0'")
                .query((rs, n) -> (Object) rs.getObject(1)).list();
        assertThat(superseded).containsExactly((Object) null);
        assertThat(seen(MAYA)).containsExactly("NW-HR-POL-001:3.0");
    }

    @Test
    void withdrawingTheCurrentVersionDoesNotReviveTheOldOne() {
        fixtures.add(Spec.of("NW-HR-POL-001", "2.1").start("2025-01-01"), small(), true);
        PolicyDocument current = fixtures.add(Spec.of("NW-HR-POL-001", "3.0"), small(), true);
        store.withdraw(PolicyFixtures.NORTHWIND, current.id(), 27);
        assertThat(seen(MAYA)).isEmpty();
    }

    @Test
    void twoPublishersAtOnceLeaveOneCurrentVersion() {
        PolicyDocument a = fixtures.add(Spec.of("NW-HR-POL-001", "5"), small(), false);
        PolicyDocument b = fixtures.add(Spec.of("NW-HR-POL-001", "6").start("2026-02-01"), small(), false);
        CompletableFuture<?> one = CompletableFuture.runAsync(() -> fixtures.publish(a.id(), Spec.of("NW-HR-POL-001", "5")));
        CompletableFuture<?> two = CompletableFuture
                .runAsync(() -> fixtures.publish(b.id(), Spec.of("NW-HR-POL-001", "6").start("2026-02-01")));
        CompletableFuture.allOf(one, two).join();
        assertThat(seen(MAYA)).containsExactly("NW-HR-POL-001:6");
    }

    @Test
    void aFailedReindexKeepsTheOldChunks() {
        PolicyDocument d = fixtures.add(Spec.of("NW-HR-POL-001", "3.0"), small(), true);
        var bad = new PolicyStore.NewChunk(small().get(0), new float[] {1f, 2f});
        assertThatThrownBy(() -> store.replaceChunks(d.id(), List.of(bad), List.of(), Map.of()))
                .isInstanceOf(RuntimeException.class);
        assertThat(seen(MAYA)).containsExactly("NW-HR-POL-001:3.0");
    }

    // ---- the worker ---------------------------------------------------------------------------------------

    @Test
    void unfinishedWorkResumesAfterARestartOrIsMarkedFailed() throws IOException {
        Path folder = Path.of(filesDir);
        Files.createDirectories(folder);
        try (var old = Files.list(folder)) {
            for (Path p : old.toList()) {
                Files.delete(p);
            }
        }
        byte[] handbook = Files.readAllBytes(Path.of("sample_docs", "handbook_v3.0.md"));
        UUID resumed = processing("NW-HR-POL-001", 1, handbook, folder);
        UUID tried = processing("OTHER", 3, handbook, folder);
        Files.writeString(folder.resolve("orphan.md"), "left behind by a crash");
        worker.sweep();
        while (worker.processNext()) {
            // until nothing is waiting
        }
        Map<String, String> statuses = new java.util.HashMap<>();
        jdbc.sql("SELECT doc_key, status FROM policy_document").query((rs, n) -> {
            statuses.put(rs.getString(1), rs.getString(2));
            return 1;
        }).list();
        assertThat(statuses).containsEntry("NW-HR-POL-001", "ready").containsEntry("OTHER", "failed");
        assertThat(folder.resolve("orphan.md")).doesNotExist();
        assertThat(resumed).isNotEqualTo(tried);
    }

    private UUID processing(String key, int attempts, byte[] file, Path folder) throws IOException {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO policy_document (id, company_id, company_name, status, file_name, file_kind, sha256,
                    attempts, reindex, warnings, suggested, doc_key, offices, contract_types, audience, uploaded_by,
                    created_at, updated_at)
                VALUES (:id, 1, 'x', 'processing', 'h.md', 'md', :h, :a, false, ARRAY[]::text[], CAST('{}' AS jsonb),
                    :key, ARRAY[]::text[], ARRAY[]::text[], 'all', 27, now(), now())
                """).param("id", id).param("h", id.toString().replace("-", "")).param("a", attempts).param("key", key)
                .update();
        Files.write(folder.resolve(id + ".md"), file);
        return id;
    }
}
