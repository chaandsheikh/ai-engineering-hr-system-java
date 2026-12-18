package org.studyeasy.hrassistant.policy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** ms-marco-MiniLM-L6-v2: scores a question against a passage. Higher is a better match. */
public class Reranker {

    public static final String REPOSITORY = "cross-encoder/ms-marco-MiniLM-L6-v2";
    public static final String REVISION = "233902d25c440f23af6f7d6e94d2946bac0bee0a";

    private final OnnxModel model;

    public Reranker(int threads, Path cache) {
        this.model = new OnnxModel(REPOSITORY, REVISION, 384, threads, cache);
    }

    public void load() {
        model.load();
    }

    public List<Double> scores(String question, List<String> passages) {
        List<Double> out = new ArrayList<>();
        for (int from = 0; from < passages.size(); from += 16) {
            List<String> batch = passages.subList(from, Math.min(from + 16, passages.size()));
            OnnxModel.Output run = model.run(java.util.Collections.nCopies(batch.size(), question), batch);
            for (float[] logits : run.logits()) {
                out.add((double) logits[0]);
            }
        }
        return out;
    }
}
