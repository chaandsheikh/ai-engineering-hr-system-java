package org.studyeasy.hrassistant.policy;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One ONNX model from Hugging Face, pinned to a revision, run on the CPU. Both search models use it:
 * it tokenizes (truncated to {@code maxTokens}, padded to the longest text of the batch), runs the
 * model, and returns the raw output and the attention mask. No text leaves this process.
 */
class OnnxModel {

    /** What a run returns: the model's first output, and which positions were real tokens. */
    record Output(float[][][] tokens, float[][] logits, long[][] mask) {}

    private static final Logger log = LoggerFactory.getLogger(OnnxModel.class);

    private final String repository;
    private final String revision;
    private final int maxTokens;
    private final int threads;
    private final Path cache;
    private OrtEnvironment environment;
    private OrtSession session;
    private HuggingFaceTokenizer tokenizer;
    private Set<String> inputs;

    OnnxModel(String repository, String revision, int maxTokens, int threads, Path cache) {
        this.repository = repository;
        this.revision = revision;
        this.maxTokens = maxTokens;
        this.threads = threads;
        this.cache = cache;
    }

    String name() {
        return repository;
    }

    synchronized void load() {
        if (session != null) {
            return;
        }
        long started = System.nanoTime();
        try {
            Path model = file("onnx/model.onnx");
            Path tokenizerFile = file("tokenizer.json");
            tokenizer = HuggingFaceTokenizer.newInstance(tokenizerFile,
                    Map.of("truncation", "true", "maxLength", String.valueOf(maxTokens), "padding", "true"));
            environment = OrtEnvironment.getEnvironment();
            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                options.setIntraOpNumThreads(threads);
                // Give memory back instead of keeping the largest batch ever seen.
                options.setCPUArenaAllocator(false);
                session = environment.createSession(model.toString(), options);
            }
            inputs = session.getInputNames();
        } catch (IOException | OrtException e) {
            throw new IllegalStateException("model not loaded: " + repository, e);
        }
        log.info("model loaded model={} load_ms={}", repository, (System.nanoTime() - started) / 1_000_000);
    }

    /** How many tokens the model will see for this text (after truncation); for the tests. */
    int tokens(String text) {
        load();
        return tokenizer.encode(text).getIds().length;
    }

    /** Runs a batch of texts, or of (question, passage) pairs when {@code pairs} is given. */
    synchronized Output run(List<String> texts, List<String> pairs) {
        load();
        try {
            Encoding[] encoded = new Encoding[texts.size()];
            for (int i = 0; i < encoded.length; i++) {
                encoded[i] = pairs == null ? tokenizer.encode(texts.get(i))
                        : tokenizer.encode(texts.get(i), pairs.get(i));
            }
            int width = 0;
            for (Encoding e : encoded) {
                width = Math.max(width, e.getIds().length);
            }
            long[][] ids = new long[encoded.length][width];
            long[][] mask = new long[encoded.length][width];
            long[][] types = new long[encoded.length][width];
            for (int i = 0; i < encoded.length; i++) {
                long[] id = encoded[i].getIds();
                long[] m = encoded[i].getAttentionMask();
                long[] t = encoded[i].getTypeIds();
                for (int j = 0; j < id.length; j++) {
                    ids[i][j] = id[j];
                    mask[i][j] = m[j];
                    types[i][j] = t[j];
                }
            }
            Map<String, OnnxTensor> feed = new HashMap<>();
            try {
                feed.put("input_ids", OnnxTensor.createTensor(environment, ids));
                feed.put("attention_mask", OnnxTensor.createTensor(environment, mask));
                feed.put("token_type_ids", OnnxTensor.createTensor(environment, types));
                feed.keySet().retainAll(inputs);
                try (OrtSession.Result result = session.run(feed)) {
                    Object value = result.get(0).getValue();
                    return value instanceof float[][][] t ? new Output(t, null, mask)
                            : new Output(null, (float[][]) value, mask);
                }
            } finally {
                feed.values().forEach(OnnxTensor::close);
            }
        } catch (OrtException e) {
            throw new IllegalStateException("model failed: " + repository, e);
        }
    }

    /** The file from the volume, or downloaded once from the pinned revision. */
    private Path file(String name) throws IOException {
        Path target = cache.resolve(repository.replace('/', '_') + "_" + revision.substring(0, 12))
                .resolve(name.replace('/', '_'));
        if (Files.exists(target)) {
            return target;
        }
        Files.createDirectories(target.getParent());
        URI uri = URI.create("https://huggingface.co/" + repository + "/resolve/" + revision + "/" + name);
        Path part = target.resolveSibling(target.getFileName() + ".part");
        try (InputStream in = uri.toURL().openStream()) {
            Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        log.info("model file downloaded model={} file={}", repository, name);
        return target;
    }
}
