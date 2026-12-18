package org.studyeasy.hrassistant.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The two real models, no database. */
@Tag("pgvector")
class ModelsSmokeTest {

    static final Path CACHE = Path.of(System.getProperty("user.home"), ".hr-assistant-models");

    @Test
    void embeddingsAreUnitVectorsAndTheRerankerPrefersTheRightPassage() {
        LocalEmbeddings embeddings = new LocalEmbeddings(2, CACHE);
        float[] a = embeddings.embedQuery("How long is maternity leave?");
        float[] b = embeddings.embedQuery("Maternity leave lasts 18 weeks.");
        float[] c = embeddings.embedQuery("The car park closes at nine.");
        assertThat(a).hasSize(384);
        assertThat(dot(a, a)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-4));
        assertThat(dot(a, b)).isGreaterThan(dot(a, c));
        Reranker reranker = new Reranker(2, CACHE);
        List<Double> scores = reranker.scores("How long is maternity leave?",
                List.of("Maternity leave lasts 18 weeks.", "The car park closes at nine."));
        System.out.println("SCORES " + scores + " dot " + dot(a, b) + " " + dot(a, c));
        assertThat(scores.get(0)).isGreaterThan(scores.get(1));
    }

    @Test
    void textIsCutAtTheSameLengthAsInPython() {
        String longText = "Carried-over days must be used by the date in this section. ".repeat(100);
        String chunk = longText.substring(0, 900);
        OnnxModel embedder = new OnnxModel(LocalEmbeddings.REPOSITORY, LocalEmbeddings.REVISION, 256, 2, CACHE);
        OnnxModel ranker = new OnnxModel(Reranker.REPOSITORY, Reranker.REVISION, 384, 2, CACHE);
        System.out.println("TOKENS 900 chars: embedder " + embedder.tokens(chunk) + ", long text: embedder "
                + embedder.tokens(longText) + ", reranker " + ranker.tokens(longText));
        assertThat(embedder.tokens(longText)).isEqualTo(256);
        assertThat(ranker.tokens(longText)).isEqualTo(384);
        assertThat(embedder.tokens(chunk)).isLessThan(256);
    }

    private static double dot(float[] x, float[] y) {
        double s = 0;
        for (int i = 0; i < x.length; i++) {
            s += x[i] * y[i];
        }
        return s;
    }
}
