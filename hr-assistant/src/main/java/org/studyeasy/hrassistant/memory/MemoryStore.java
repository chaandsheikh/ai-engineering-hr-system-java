package org.studyeasy.hrassistant.memory;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.history.Message;
import org.studyeasy.hrassistant.history.MessageRepository;

/**
 * Every read and write of the chat memory, always by employee id. The row of an employee is locked while messages
 * are saved, and every later write names the epoch and version it was based on, so a slow update cannot bring back
 * a forgotten chat or overwrite a newer one.
 */
@Service
public class MemoryStore {

    /** What a question finds: the notes, and the saved messages after the last forgetting, as question and answer pairs. */
    public record Snapshot(int epoch, State state, String summary, List<Turn> turns) {}

    /** What the background notes start from. */
    public record NotesWork(int version, State state, long notedTo, List<Turn> turns) {}

    private static final int RECENT_MESSAGES = 24;
    private static final int NOTES_MESSAGES = 120;

    @PersistenceContext
    private EntityManager em;
    private final MemoryRepository rows;
    private final MessageRepository messages;
    private final Clock clock;
    private final int quietMinutes;
    private final boolean postgres;

    public MemoryStore(MemoryRepository rows, MessageRepository messages, Clock clock, AssistantProperties props,
                       @Value("${spring.datasource.url}") String datasourceUrl) {
        this.rows = rows;
        this.messages = messages;
        this.clock = clock;
        this.quietMinutes = props.chatQuietMinutes();
        this.postgres = datasourceUrl.startsWith("jdbc:postgresql");
    }

    /**
     * This employee's row, locked until the transaction ends, and already emptied if the chat has been quiet too
     * long. Call it inside a transaction.
     */
    @Transactional
    public MemoryRow lock(int employeeId) {
        if (postgres) {
            // Never keep an answer waiting for another question of the same person.
            em.createNativeQuery("SET LOCAL lock_timeout = '1s'").executeUpdate();
        }
        Instant now = clock.instant();
        rows.insertIfMissing(employeeId, messages.lastIdOf(employeeId), now);
        MemoryRow row = rows.lockById(employeeId).orElseThrow();
        if (row.getLastActive().isBefore(now.minus(Duration.ofMinutes(quietMinutes)))) {
            empty(row);
        }
        return row;
    }

    /** Forgets the chat of this row. The saved messages stay; they are only no longer sent. */
    @Transactional
    public void empty(MemoryRow row) {
        row.empty(messages.lastIdOf(row.getEmployeeId()), clock.instant());
    }

    @Transactional
    public void touch(MemoryRow row, Long answerId, boolean forgottenMeanwhile) {
        if (forgottenMeanwhile) {
            row.setStartsAfter(answerId); // an exchange of a chat that was forgotten meanwhile is never remembered
        }
        row.touch(clock.instant());
    }

    /** What is remembered, read under the lock. */
    @Transactional
    public Snapshot read(int employeeId) {
        MemoryRow row = lock(employeeId);
        return new Snapshot(row.getEpoch(), row.getState(), row.getSummary(),
                turnsOf(oldestFirst(employeeId, row.getStartsAfter(), RECENT_MESSAGES)));
    }

    /** Where the notes of a chat stand, or null if that chat is gone or was forgotten (another epoch). */
    @Transactional(readOnly = true)
    public NotesWork notesWork(int employeeId, int epoch) {
        MemoryRow row = rows.findById(employeeId).orElse(null);
        if (row == null || row.getEpoch() != epoch) {
            return null;
        }
        return new NotesWork(row.getVersion(), row.getState(), row.getNotedTo(),
                turnsOf(oldestFirst(employeeId, row.getStartsAfter(), NOTES_MESSAGES)));
    }

    /** False if the row changed since it was read. Never an entity save: only this guarded update. */
    @Transactional
    public boolean saveNotes(int employeeId, int epoch, int version, State state, String summary, long notedTo) {
        return rows.saveNotes(employeeId, epoch, version, state.json(), summary, notedTo) > 0;
    }

    /** Logout: the saved messages stay readable in the panel, but nothing is remembered. */
    @Transactional
    public void forget(int employeeId) {
        empty(lock(employeeId));
    }

    @Transactional
    public int forgetQuiet() {
        return rows.forgetQuiet(clock.instant().minus(Duration.ofMinutes(quietMinutes)));
    }

    private List<Message> oldestFirst(int employeeId, long after, int limit) {
        List<Message> newest = new ArrayList<>(messages.newestAfter(employeeId, after, Limit.of(limit)));
        Collections.reverse(newest);
        return newest;
    }

    /** Saved messages, oldest first, as question and answer pairs. */
    static List<Turn> turnsOf(List<Message> saved) {
        List<Turn> turns = new ArrayList<>();
        Message question = null;
        for (Message m : saved) {
            if (m.getRole().equals("user")) {
                question = m;
            } else if (question != null) {
                turns.add(new Turn(m.getId(), question.getContent(), m.getContent(), m.getIntent()));
                question = null;
            }
        }
        return turns;
    }
}
