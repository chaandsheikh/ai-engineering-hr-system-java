package org.studyeasy.hrassistant.policy;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.horilla.HorillaException;
import org.studyeasy.hrassistant.policy.PolicyStore.ChunkRow;

/**
 * Hybrid search: filter (inside the SQL) -> by meaning and by keyword, ten each -> fuse by rank -> rerank ->
 * keep the best few above the cut-off -> check permission once more. Holds the models; nothing about a person is kept.
 */
@Service
public class PolicySearch implements PolicySearcher {

    private static final Logger log = LoggerFactory.getLogger(PolicySearch.class);

    static final int CANDIDATES = 10;
    static final int RRF_K = 60;

    private final PolicyStore store;
    private final PolicyReader reader;
    private final LocalEmbeddings embeddings;
    private final Reranker reranker;
    private final PolicySettings settings;

    @Autowired
    public PolicySearch(PolicyStore store, PolicyReader reader, PolicySettings settings) {
        this(store, reader, settings, new LocalEmbeddings(settings.modelThreads(), java.nio.file.Path.of(settings.modelCache())),
                new Reranker(settings.modelThreads(), java.nio.file.Path.of(settings.modelCache())));
    }

    public PolicySearch(PolicyStore store, PolicyReader reader, PolicySettings settings, LocalEmbeddings embeddings,
                        Reranker reranker) {
        this.store = store;
        this.reader = reader;
        this.settings = settings;
        this.embeddings = embeddings;
        this.reranker = reranker;
    }

    /** Scores for the evaluation, with the same model the search uses. */
    public List<Double> rerankerScores(String question, List<String> passages) {
        return reranker.scores(question, passages);
    }

    public LocalEmbeddings embeddings() {
        return embeddings;
    }

    @Override
    public void load() {
        try {
            embeddings.load();
            reranker.load();
        } catch (RuntimeException e) { // tried again on the next question; chat works meanwhile
            log.warn("policy models not loaded error={}", e.getClass().getSimpleName());
        }
    }

    /**
     * Reciprocal rank fusion: each list votes 1 / (k + rank). Ranks, not scores, because the two searches
     * score on different scales.
     */
    public static List<Long> fuse(List<List<Long>> rankings, int k) {
        Map<Long, Double> votes = new HashMap<>();
        for (List<Long> ranking : rankings) {
            for (int i = 0; i < ranking.size(); i++) {
                votes.merge(ranking.get(i), 1.0 / (k + i + 1), Double::sum);
            }
        }
        return votes.keySet().stream()
                .sorted(Comparator.<Long, Double>comparing(votes::get).reversed().thenComparing(Comparator.naturalOrder()))
                .toList();
    }

    @Override
    public Found search(CurrentUser user, String query) {
        long started = System.nanoTime();
        Reader facts = reader.readReader(user);
        long factsMs = (System.nanoTime() - started) / 1_000_000;
        List<Hit> hits;
        try {
            hits = retrieve(facts, query);
        } catch (HorillaException e) {
            throw e;
        } catch (RuntimeException e) { // the database is down, or a model could not be loaded or run
            log.warn("policy search failed error={}", e.getClass().getSimpleName());
            throw new Unavailable();
        }
        log.info("policy search found={} facts_ms={} ms={}",
                hits.isEmpty() ? "-" : String.join(",", hits.stream()
                        .map(h -> h.docKey() + ":" + h.section() + "=" + h.score()).toList()),
                factsMs, (System.nanoTime() - started) / 1_000_000);
        return new Found(hits, facts);
    }

    /** The search itself for one reader; public so the evaluation can ask as any reader. */
    public List<Hit> retrieve(Reader facts, String query) {
        float[] vector = embeddings.embedQuery(query);
        List<ChunkRow> meaning = store.byMeaning(facts, vector, CANDIDATES);
        List<ChunkRow> keyword = store.byKeyword(facts, query, CANDIDATES);
        Map<Long, ChunkRow> rows = new LinkedHashMap<>();
        meaning.forEach(r -> rows.put(r.id(), r));
        keyword.forEach(r -> rows.putIfAbsent(r.id(), r));
        List<Long> order = fuse(List.of(meaning.stream().map(ChunkRow::id).toList(),
                keyword.stream().map(ChunkRow::id).toList()), RRF_K);
        List<String> passages = order.stream().map(i -> rows.get(i).path() + "\n" + rows.get(i).text()).toList();
        List<Double> scores = passages.isEmpty() ? List.of() : reranker.scores(query, passages);
        List<Hit> ranked = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            ranked.add(hit(rows.get(order.get(i)), scores.get(i)));
        }
        ranked.sort(Comparator.comparingDouble(Hit::score).reversed());
        List<Hit> best = ranked.stream().filter(h -> h.score() >= settings.minScore()).limit(settings.topK()).toList();
        // Asked again at the last moment: a withdrawal while we were ranking counts.
        Set<Long> allowed = store.stillVisible(facts, best.stream().map(Hit::id).toList());
        return best.stream().filter(h -> allowed.contains(h.id())).toList();
    }

    /** Every candidate with its score, for the evaluation's cut-off table. */
    public static Hit hit(ChunkRow r, double score) {
        return new Hit(r.id(), r.documentId(), r.docKey(), r.document(), r.version(), r.section(), r.title(), r.path(),
                r.text(), r.page(), r.suspicious(), r.offices(), Math.round(score * 100.0) / 100.0);
    }
}
