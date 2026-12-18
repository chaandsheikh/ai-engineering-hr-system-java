package org.studyeasy.hrassistant.policy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.policy.PolicyStore.NewChunk;

/**
 * Processes uploaded documents in the background, one at a time. The queue is the database: whatever was
 * unfinished at a restart is picked up again, or marked failed after three tries.
 */
@Component
public class PolicyWorker {

    private static final Logger log = LoggerFactory.getLogger(PolicyWorker.class);
    private static final int RETRY_SECONDS = 30;

    private final PolicyStore store;
    private final PolicyReading reading;
    private final PolicySearch search;
    private final PolicySettings settings;
    private final Semaphore wake = new Semaphore(0);

    public PolicyWorker(PolicyStore store, PolicyReading reading, PolicySearch search, PolicySettings settings) {
        this.store = store;
        this.reading = reading;
        this.search = search;
        this.settings = settings;
    }

    public static Path filePath(String folder, PolicyDocument document) {
        return Path.of(folder, document.id() + "." + document.fileKind());
    }

    /** A new upload or a reindex is waiting. */
    public void wake() {
        wake.release();
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (!settings.worker()) {
            return;
        }
        Thread.ofPlatform().name("policy-worker").daemon().start(this::run);
        if (settings.preload()) {
            Thread.ofPlatform().name("policy-models").daemon().start(search::load);
        }
    }

    private void run() {
        boolean swept = false;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                wake.drainPermits();
                if (!swept) {
                    sweep();
                    swept = true;
                }
                while (processNext()) {
                    // one document after another
                }
                wake.acquire();
            } catch (InterruptedException e) {
                return;
            } catch (DataAccessException | IOException e) {
                log.warn("policy worker waiting error={}", e.getClass().getSimpleName());
                try {
                    wake.tryAcquire(RETRY_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException i) {
                    return;
                }
            }
        }
    }

    /** Remove files whose document is gone (a crash between the two deletes). */
    void sweep() throws IOException {
        Path folder = Path.of(settings.filesDir());
        if (!Files.isDirectory(folder)) {
            return;
        }
        List<Path> files;
        try (Stream<Path> listing = Files.list(folder)) { // before the query: never a newer upload
            files = listing.toList();
        }
        Set<String> known = new HashSet<>();
        store.allIds().forEach(id -> known.add(id.toString()));
        for (Path file : files) {
            String name = file.getFileName().toString();
            String stem = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
            if (!known.contains(stem)) {
                Files.deleteIfExists(file);
            }
        }
    }

    /** One document, if one is waiting. False when there is nothing to do. */
    public boolean processNext() {
        Optional<PolicyDocument> next = store.claimNext();
        if (next.isEmpty()) {
            return false;
        }
        PolicyDocument document = next.get();
        List<NewChunk> chunks;
        ParseResult parsed;
        try {
            Path file = filePath(settings.filesDir(), document);
            if (!Files.exists(file)) {
                throw new PolicyReading.ParseFailed("The stored file is missing. Please upload it again.");
            }
            parsed = reading.read(file, document.fileKind(), document.fileName());
            List<String> texts = parsed.chunks().stream().map(c -> c.path() + "\n" + c.text()).toList();
            List<float[]> vectors = search.embeddings().embedDocuments(texts);
            chunks = new ArrayList<>();
            for (int i = 0; i < vectors.size(); i++) {
                chunks.add(new NewChunk(parsed.chunks().get(i), vectors.get(i)));
            }
        } catch (RuntimeException e) {
            log.warn("policy failed id={} error={}", document.id(), e.getClass().getSimpleName());
            store.fail(document.id(), e instanceof PolicyReading.ParseFailed
                    ? e.getMessage() : "Indexing this file failed.");
            return true;
        }
        store.replaceChunks(document.id(), chunks, parsed.warnings(), parsed.suggested());
        log.info("policy indexed id={} chunks={}", document.id(), chunks.size());
        return true;
    }
}
