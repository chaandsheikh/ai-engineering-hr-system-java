package org.studyeasy.hrassistant.memory;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * What the assistant remembers of one employee's current chat: only their own words ({@link ChatContext}). Emptied
 * after a quiet time, at logout and by Clear chat. The employee id comes from the verified login; it is not a
 * foreign key, because employees live in Horilla.
 */
@Entity
@Table(name = "chat_memory")
public class MemoryRow {

    @Id
    @Column(name = "horilla_employee_id")
    private int employeeId;
    private String state;
    private String summary;
    /** Messages up to this id are never sent to Claude. */
    private long startsAfter;
    /** The last message already in the notes. */
    private long notedTo;
    /** Goes up when the chat is forgotten. */
    private int epoch;
    /** Goes up with every update of the notes. */
    private int version;
    private Instant lastActive;

    protected MemoryRow() {}

    public int getEmployeeId() {
        return employeeId;
    }

    public State getState() {
        return State.parse(state);
    }

    public String getSummary() {
        return summary;
    }

    public long getStartsAfter() {
        return startsAfter;
    }

    public int getVersion() {
        return version;
    }

    public long getNotedTo() {
        return notedTo;
    }

    public int getEpoch() {
        return epoch;
    }

    public Instant getLastActive() {
        return lastActive;
    }

    void setStartsAfter(long id) {
        this.startsAfter = id;
    }

    void touch(Instant now) {
        this.lastActive = now;
    }

    /** Forgets the chat. The new epoch makes any update still under way come to nothing. */
    void empty(long lastMessageId, Instant now) {
        this.state = State.EMPTY.json();
        this.summary = "";
        this.startsAfter = Math.max(lastMessageId, startsAfter);
        this.notedTo = this.startsAfter;
        this.epoch++;
        this.lastActive = now;
    }
}
