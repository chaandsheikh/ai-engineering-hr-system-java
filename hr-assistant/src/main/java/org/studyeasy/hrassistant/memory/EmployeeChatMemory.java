package org.studyeasy.hrassistant.memory;

import java.util.List;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.stereotype.Component;

/**
 * Spring AI's {@link ChatMemory}, as the holder of the messages that may be sent to Claude. The conversation id is
 * the verified employee id (never a number from the browser).
 *
 * <p>{@code get} gives the employee's last questions and, for each, the answer or its marker (see
 * {@link ChatContext}). {@code clear} forgets the chat. {@code add} does nothing on purpose: an exchange is saved
 * by the ConversationStore after the answer has been checked, because only then are its intent and epoch known.
 */
@Component
public class EmployeeChatMemory implements ChatMemory {

    private final MemoryStore store;

    public EmployeeChatMemory(MemoryStore store) {
        this.store = store;
    }

    @Override
    public void add(String conversationId, List<Message> messages) {
        // Saved after the checks, with the intent: ConversationStore.saveExchange.
    }

    @Override
    public List<Message> get(String conversationId) {
        return ChatContext.sendable(store.read(Integer.parseInt(conversationId)).turns());
    }

    @Override
    public void clear(String conversationId) {
        store.forget(Integer.parseInt(conversationId));
    }
}
