package org.studyeasy.hrassistant.policy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** all-MiniLM-L6-v2: text to a unit vector of 384 numbers. Mean of the token vectors, then length 1. */
public class LocalEmbeddings {

    // Pinned revision: a changed model would silently change every score.
    public static final String REPOSITORY = "sentence-transformers/all-MiniLM-L6-v2";
    public static final String REVISION = "1110a243fdf4706b3f48f1d95db1a4f5529b4d41";
    /** Stored with every document; the search ignores chunks made by another model. */
    public static final String MODEL_NAME = REPOSITORY + "@" + REVISION.substring(0, 12);
    public static final int DIMENSIONS = 384;

    private final OnnxModel model;

    public LocalEmbeddings(int threads, Path cache) {
        this.model = new OnnxModel(REPOSITORY, REVISION, 256, threads, cache);
    }

    public void load() {
        model.load();
    }

    public List<float[]> embedDocuments(List<String> texts) {
        List<float[]> out = new ArrayList<>();
        for (int from = 0; from < texts.size(); from += 16) {
            OnnxModel.Output run = model.run(texts.subList(from, Math.min(from + 16, texts.size())), null);
            for (int i = 0; i < run.tokens().length; i++) {
                out.add(pool(run.tokens()[i], run.mask()[i]));
            }
        }
        return out;
    }

    public float[] embedQuery(String text) {
        return embedDocuments(List.of(text)).get(0);
    }

    private static float[] pool(float[][] tokens, long[] mask) {
        float[] sum = new float[DIMENSIONS];
        double count = 0;
        for (int t = 0; t < tokens.length; t++) {
            if (mask[t] == 1) {
                count++;
                for (int d = 0; d < DIMENSIONS; d++) {
                    sum[d] += tokens[t][d];
                }
            }
        }
        double norm = 0;
        for (int d = 0; d < DIMENSIONS; d++) {
            sum[d] /= (float) count;
            norm += (double) sum[d] * sum[d];
        }
        norm = Math.sqrt(norm);
        for (int d = 0; d < DIMENSIONS; d++) {
            sum[d] /= (float) norm;
        }
        return sum;
    }

    /** pgvector's text form: [0.1,0.2,...] */
    public static String literal(float[] vector) {
        StringBuilder text = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            text.append(i == 0 ? "" : ",").append(vector[i]);
        }
        return text.append(']').toString();
    }
}
