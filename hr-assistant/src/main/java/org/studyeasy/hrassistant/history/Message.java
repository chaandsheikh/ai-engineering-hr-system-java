package org.studyeasy.hrassistant.history;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** One line of a conversation: role is "user" or "assistant". Only text is stored, never audio. */
@Entity
@Table(name = "message")
public class Message {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private UUID conversationId;
    private String role;
    private String content;
    private String intent;
    private Instant createdAt = Instant.now();

    protected Message() {}

    public Message(UUID conversationId, String role, String content, String intent) {
        this.conversationId = conversationId;
        this.role = role;
        this.content = content;
        this.intent = intent;
    }

    public Long getId() {
        return id;
    }

    public String getRole() {
        return role;
    }

    public String getIntent() {
        return intent;
    }

    public String getContent() {
        return content;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
