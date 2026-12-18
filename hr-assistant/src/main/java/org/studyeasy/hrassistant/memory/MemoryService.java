package org.studyeasy.hrassistant.memory;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The chat memory of one employee: read before a question, updated after the answer. The employee id always comes
 * from the verified login; nothing here takes a chat number.
 */
@Service
public class MemoryService {

    private static final Logger log = LoggerFactory.getLogger(MemoryService.class);

    /** Of the bridge's 10 seconds: a slow database means an answer without the chat. */
    static final long READ_MILLIS = 800;
    static final int MAX_NEW_TURNS = 20;

    private final MemoryStore store;
    private final NotesWriter notes;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicInteger running = new AtomicInteger();

    public MemoryService(MemoryStore store, NotesWriter notes) {
        this.store = store;
        this.notes = notes;
    }

    /** What is remembered, or null when it cannot be read in time: then the question is simply answered without it. */
    public Chat recall(int employeeId) {
        Future<Chat> task = keep(() -> {
            MemoryStore.Snapshot s = store.read(employeeId);
            String last = s.turns().isEmpty() ? null : s.turns().get(s.turns().size() - 1).intent();
            return new Chat(s.epoch(), s.state(), s.summary(), ChatContext.sendable(s.turns()), last);
        });
        String error;
        try {
            return task.get(READ_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(false);
            error = "timeout";
        } catch (ExecutionException e) {
            error = e.getCause().getClass().getSimpleName();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = "interrupted";
        }
        log.warn("memory not read employee={} error={}", employeeId, error);
        return null;
    }

    /** Updates the notes without keeping the answer waiting. */
    public void noteLater(int employeeId, int epoch) {
        keep(() -> {
            try {
                takeNotes(employeeId, epoch);
            } catch (RuntimeException e) { // the answer is already out; the next question tries again
                log.warn("notes not saved employee={} error={}", employeeId, e.getClass().getSimpleName());
            }
            return null;
        });
    }

    /** True while a read or an update is under way (tests wait for it). */
    public boolean busy() {
        return running.get() > 0;
    }

    void takeNotes(int employeeId, int epoch) {
        for (int round = 0; round < 2; round++) { // once more if a message sent at the same moment got there first
            MemoryStore.NotesWork work = store.notesWork(employeeId, epoch);
            if (work == null) {
                return; // expired, cleared or logged out meanwhile
            }
            List<Turn> turns = work.turns().stream().filter(ChatContext::mayBeSent).toList();
            String summary = ChatContext.summarise(turns.subList(0, Math.max(0, turns.size() - ChatContext.RECENT_TURNS)));
            List<Turn> fresh = turns.stream()
                    .filter(t -> t.id() > work.notedTo() && !"greeting".equals(t.intent())).toList();
            fresh = fresh.subList(Math.max(0, fresh.size() - MAX_NEW_TURNS), fresh.size());
            State state = work.state();
            long notedTo = work.notedTo();
            if (!fresh.isEmpty()) {
                Optional<NotesRules.Proposal> raw = notes.propose(state, fresh, employeeId);
                if (raw.isPresent()) {
                    String said = String.join("\n", fresh.stream().map(Turn::question).toList());
                    state = NotesRules.merge(state, raw.get(), said);
                    notedTo = fresh.get(fresh.size() - 1).id();
                }
            }
            if (store.saveNotes(employeeId, epoch, work.version(), state, summary, notedTo)) {
                return;
            }
        }
        log.info("notes left for the next question employee={}", employeeId);
    }

    private <T> Future<T> keep(java.util.concurrent.Callable<T> work) {
        running.incrementAndGet();
        return executor.submit(() -> {
            try {
                return work.call();
            } finally {
                running.decrementAndGet();
            }
        });
    }
}
