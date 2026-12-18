package org.studyeasy.hrassistant.history;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * The assistant's own table, in its own database. horillaEmployeeId is a plain number
 * from Horilla, not a foreign key: nothing of Horilla's data model is copied here.
 */
@Entity
@Table(name = "conversation")
public class Conversation {

    @Id
    private UUID id = UUID.randomUUID();
    private int horillaEmployeeId;
    private Instant createdAt = Instant.now();
    private Instant updatedAt = Instant.now();

    protected Conversation() {}

    public Conversation(int horillaEmployeeId) {
        this.horillaEmployeeId = horillaEmployeeId;
    }

    public UUID getId() {
        return id;
    }

    public int getHorillaEmployeeId() {
        return horillaEmployeeId;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void touch() {
        this.updatedAt = Instant.now();
    }
}
