package org.studyeasy.hrassistant.history;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every query filters by the verified Horilla employee id, so one user can never reach
 * another user's conversation, whatever a client sends.
 */
@Service
public class ConversationStore {

    public record Recent(UUID conversationId, List<Message> messages) {}

    private final ConversationRepository conversations;
    private final MessageRepository messages;

    public ConversationStore(ConversationRepository conversations, MessageRepository messages) {
        this.conversations = conversations;
        this.messages = messages;
    }

    /** Stores one question and its answer in the user's current conversation, in one transaction. */
    @Transactional
    public UUID saveExchange(int employeeId, String question, String reply, String intent) {
        Conversation conversation = conversations.findFirstByHorillaEmployeeIdOrderByUpdatedAtDesc(employeeId)
                .orElseGet(() -> new Conversation(employeeId));
        conversation.touch();
        conversations.save(conversation);
        messages.save(new Message(conversation.getId(), "user", question, intent));
        messages.save(new Message(conversation.getId(), "assistant", reply, intent));
        return conversation.getId();
    }

    @Transactional(readOnly = true)
    public Recent recentMessages(int employeeId) {
        return conversations.findFirstByHorillaEmployeeIdOrderByUpdatedAtDesc(employeeId)
                .map(c -> {
                    List<Message> latest = new ArrayList<>(
                            messages.findTop50ByConversationIdOrderByCreatedAtDescIdDesc(c.getId()));
                    Collections.reverse(latest);
                    return new Recent(c.getId(), latest);
                })
                .orElse(new Recent(null, List.of()));
    }

    /** The caller's own chat history, all of it. Nobody else's can be named. */
    @Transactional
    public void clear(int employeeId) {
        conversations.deleteAllOf(employeeId);
    }

    /** Deletes conversations (and, by cascade, their messages) not touched for the given days. */
    @Transactional
    public int purgeOlderThan(int days) {
        return conversations.deleteOlderThan(Instant.now().minus(Duration.ofDays(days)));
    }
}
