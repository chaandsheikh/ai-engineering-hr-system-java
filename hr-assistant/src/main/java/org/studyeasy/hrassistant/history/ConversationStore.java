package org.studyeasy.hrassistant.history;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.studyeasy.hrassistant.memory.MemoryRow;
import org.studyeasy.hrassistant.memory.MemoryStore;

/**
 * Every query filters by the verified Horilla employee id, so one user can never reach
 * another user's conversation, whatever a client sends.
 */
@Service
public class ConversationStore {

    public record Recent(UUID conversationId, List<Message> messages) {}

    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final MemoryStore memory;
    private final Clock clock;

    public ConversationStore(ConversationRepository conversations, MessageRepository messages, MemoryStore memory,
                             Clock clock) {
        this.conversations = conversations;
        this.messages = messages;
        this.memory = memory;
        this.clock = clock;
    }

    /** Stores one exchange that was not part of a remembered chat. */
    public UUID saveExchange(int employeeId, String question, String reply, String intent) {
        return saveExchange(employeeId, question, reply, intent, null);
    }

    /**
     * Stores one question and its answer in the user's current conversation, in one transaction. {@code epoch} is the
     * chat the question belonged to: if that chat was forgotten meanwhile (logout, Clear chat, a quiet time), the
     * exchange is still saved but never remembered.
     */
    @Transactional
    public UUID saveExchange(int employeeId, String question, String reply, String intent, Integer epoch) {
        MemoryRow row = memory.lock(employeeId);
        Conversation conversation = conversations.findFirstByHorillaEmployeeIdOrderByUpdatedAtDesc(employeeId)
                .orElseGet(() -> new Conversation(employeeId));
        conversation.touch();
        conversations.save(conversation);
        messages.save(new Message(conversation.getId(), "user", question, intent));
        Message answer = messages.save(new Message(conversation.getId(), "assistant", reply, intent));
        memory.touch(row, answer.getId(), epoch != null && epoch != row.getEpoch());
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

    /** The caller's own chat history, all of it, and what was remembered of it. Nobody else's can be named. */
    @Transactional
    public void clear(int employeeId) {
        MemoryRow row = memory.lock(employeeId);
        conversations.deleteAllOf(employeeId);
        memory.empty(row);
    }

    /** Messages by their own date, so a chat in daily use is trimmed too; then conversations left empty. */
    @Transactional
    public int purgeOlderThan(int days) {
        var cutoff = clock.instant().minus(Duration.ofDays(days));
        int removed = messages.deleteOlderThan(cutoff);
        conversations.deleteEmptyOlderThan(cutoff);
        return removed;
    }
}
