package org.studyeasy.hrassistant.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.studyeasy.hrassistant.policy.PolicyStore.ChunkRow;
import org.studyeasy.hrassistant.support.PgApiTest;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The retrieval evaluation, on a real pgvector database and the real models, with the 60 fixed questions of
 * the Python phase and Claude's search words for them (queries.json). Prints and writes the numbers
 * (target/rag_retrieval.md); fails when recall@5 is under 95% or a superseded or forbidden chunk is ever returned.
 * The questions and the target are not changed to suit the result.
 */
@Tag("pgvector")
class RetrievalEvaluationTest extends PgApiTest {

    record Question(String id, String who, String text, List<String> sections, List<String> facts, String kind,
                    boolean holdout) {}

    static final int K = 5;
    static final String OWN = "hybrid + rerank, own words";
    static final String CLAUDE = "hybrid + rerank, Claude's search words";
    static final List<String> STEPS = List.of("keyword only", "meaning only", "hybrid", OWN, CLAUDE);

    @Autowired
    PolicyStore store;
    @Autowired
    PolicySearch search;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    JsonMapper mapper;

    /** One question's ranked rows per step, with the reranker score where there is one. */
    record Ranked(ChunkRow row, double score) {}

    @Test
    void recallAtFiveAndNoForbiddenChunks() throws Exception {
        PolicyFixtures fixtures = new PolicyFixtures(jdbc, store, search.embeddings());
        fixtures.loadCorpus();
        List<Question> questions = mapper.readValue(Files.readString(Path.of("src/test/resources/rag/questions.json")),
                new TypeReference<List<Question>>() {});
        Map<String, String> queries = mapper.readValue(Files.readString(Path.of("src/test/resources/rag/queries.json")),
                new TypeReference<Map<String, String>>() {});
        // The reranker needs a first call to load; time the questions after it.
        search.load();

        Map<String, Map<String, List<Ranked>>> results = new LinkedHashMap<>();
        List<Long> millis = new ArrayList<>();
        for (Question q : questions) {
            Reader reader = PolicyFixtures.READERS.get(q.who());
            Map<String, List<Ranked>> own = rankings(reader, q.text());
            long started = System.nanoTime();
            Map<String, List<Ranked>> claude = rankings(reader, queries.get(q.text()));
            millis.add((System.nanoTime() - started) / 1_000_000);
            own.put(CLAUDE, claude.get(OWN));
            results.put(q.id(), own);
        }

        List<Question> tuning = questions.stream().filter(q -> !q.holdout()).toList();
        List<Question> held = questions.stream().filter(Question::holdout).toList();
        StringBuilder out = new StringBuilder("# Retrieval evaluation (Java)\n\n");
        out.append("## Search steps, one chunk per rule (recall@").append(K).append(")\n\n");
        out.append("| Step | Tuning set (").append(answerable(tuning)).append(" questions) | Holdout set (")
                .append(answerable(held)).append(") | Missed |\n|---|---|---|---|\n");
        Map<String, Double> tune = new LinkedHashMap<>();
        Map<String, Double> hold = new LinkedHashMap<>();
        for (String step : STEPS) {
            List<String> missedA = new ArrayList<>();
            List<String> missedB = new ArrayList<>();
            double a = recall(results, step, tuning, missedA);
            double b = recall(results, step, held, missedB);
            tune.put(step, a);
            hold.put(step, b);
            missedA.addAll(missedB);
            out.append("| %s | %.1f%% | %.1f%% | %s |\n".formatted(step, a * 100, b * 100,
                    missedA.isEmpty() ? "-" : String.join(", ", missedA)));
        }

        List<String> leaks = new ArrayList<>();
        for (Question q : questions) {
            Reader reader = PolicyFixtures.READERS.get(q.who());
            for (String step : List.of("hybrid", CLAUDE)) {
                for (Ranked r : results.get(q.id()).get(step)) {
                    String key = r.row().docKey() + ":" + r.row().version();
                    if (!PolicyFixtures.allowedFor(reader).contains(key)) {
                        leaks.add(q.id() + " " + key);
                    }
                }
            }
        }
        out.append("\nSuperseded, withdrawn, draft, future, expired or forbidden chunks: **%d**\n".formatted(leaks.size()));
        leaks.forEach(l -> out.append("- ").append(l).append('\n'));

        out.append("\n## Scores for the cut-off (Claude's search words)\n\n"
                + "| Question | Set | Expected | Best right score | Top score | Top section |\n|---|---|---|---|---|---|\n");
        for (Question q : questions) {
            List<Ranked> ranked = results.get(q.id()).get(CLAUDE);
            Double right = ranked.stream().filter(r -> hit(q, r.row())).map(Ranked::score)
                    .max(Comparator.naturalOrder()).orElse(null);
            out.append("| %s (%s) | %s | %s | %s | %s | %s |\n".formatted(q.text(), q.who(),
                    q.holdout() ? "holdout" : "tuning", q.sections().isEmpty() ? q.kind() : "yes",
                    right == null ? "-" : "%.2f".formatted(right),
                    ranked.isEmpty() ? "-" : "%.2f".formatted(ranked.get(0).score()),
                    ranked.isEmpty() ? "-" : ranked.get(0).row().section()));
        }
        List<Long> sorted = millis.stream().sorted().toList();
        out.append("\nSearch and rerank time per question: median %d ms, slowest %d ms (this machine, 2 threads).\n"
                .formatted(sorted.get(sorted.size() / 2), sorted.get(sorted.size() - 1)));
        Files.writeString(Path.of("target", "rag_retrieval.md"), out.toString(), StandardCharsets.UTF_8);
        System.out.println(out);

        assertThat(leaks).as("superseded or forbidden chunks returned").isEmpty();
        assertThat(tune.get(CLAUDE)).as("recall@5 tuning, Claude's search words").isGreaterThanOrEqualTo(0.95);
        assertThat(hold.get(CLAUDE)).as("recall@5 holdout, Claude's search words").isGreaterThanOrEqualTo(0.95);
    }

    private Map<String, List<Ranked>> rankings(Reader reader, String text) {
        float[] vector = search.embeddings().embedQuery(text);
        List<ChunkRow> meaning = store.byMeaning(reader, vector, PolicySearch.CANDIDATES);
        List<ChunkRow> keyword = store.byKeyword(reader, text, PolicySearch.CANDIDATES);
        Map<Long, ChunkRow> rows = new LinkedHashMap<>();
        meaning.forEach(r -> rows.put(r.id(), r));
        keyword.forEach(r -> rows.putIfAbsent(r.id(), r));
        List<Long> order = PolicySearch.fuse(List.of(meaning.stream().map(ChunkRow::id).toList(),
                keyword.stream().map(ChunkRow::id).toList()), PolicySearch.RRF_K);
        List<String> passages = order.stream().map(i -> rows.get(i).path() + "\n" + rows.get(i).text()).toList();
        List<Double> scores = passages.isEmpty() ? List.of() : search.rerankerScores(text, passages);
        List<Ranked> reranked = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            reranked.add(new Ranked(rows.get(order.get(i)), scores.get(i)));
        }
        reranked.sort(Comparator.comparingDouble(Ranked::score).reversed());
        Map<String, List<Ranked>> out = new LinkedHashMap<>();
        out.put("keyword only", keyword.stream().map(r -> new Ranked(r, 0)).toList());
        out.put("meaning only", meaning.stream().map(r -> new Ranked(r, 0)).toList());
        out.put("hybrid", order.stream().map(i -> new Ranked(rows.get(i), 0)).toList());
        out.put(OWN, reranked);
        return out;
    }

    private static boolean hit(Question q, ChunkRow row) {
        return q.sections().stream().anyMatch(w -> {
            String[] parts = w.split(":");
            return row.docKey().equals(parts[0]) && parts[1].equals(row.section());
        });
    }

    private static long answerable(List<Question> questions) {
        return questions.stream().filter(q -> !q.sections().isEmpty()).count();
    }

    private static double recall(Map<String, Map<String, List<Ranked>>> results, String step, List<Question> questions,
                                 List<String> missed) {
        List<Question> answerable = questions.stream().filter(q -> !q.sections().isEmpty()).toList();
        for (Question q : answerable) {
            boolean found = results.get(q.id()).get(step).stream().limit(K).anyMatch(r -> hit(q, r.row()));
            if (!found) {
                missed.add(q.id());
            }
        }
        return 1.0 - (double) missed.size() / answerable.size();
    }

    @SuppressWarnings("unused")
    private static String names(List<Question> list) {
        return list.stream().map(Question::id).collect(Collectors.joining(", "));
    }
}
