package org.studyeasy.hrassistant.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.studyeasy.hrassistant.assistant.Answer;
import org.studyeasy.hrassistant.assistant.AssistantService;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.dto.ChatResponse;
import org.studyeasy.hrassistant.history.ConversationStore;
import org.studyeasy.hrassistant.memory.Chat;
import org.studyeasy.hrassistant.memory.MemoryService;

/** The one path for a question, typed or spoken: answer it, then save the text of the exchange. */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final AssistantService assistant;
    private final ConversationStore store;
    private final MemoryService memory;

    public ChatService(AssistantService assistant, ConversationStore store, MemoryService memory) {
        this.assistant = assistant;
        this.store = store;
        this.memory = memory;
    }

    public ChatResponse answerAndSave(CurrentUser user, String question, String channel) {
        // What is remembered of this employee's chat, or nothing if it cannot be read in time.
        Chat chat = memory.recall(user.employeeId());
        // Horilla errors (not signed in, unavailable) travel up and become 401 or 503.
        Answer answer = assistant.answer(user, question, chat);

        java.util.UUID conversationId = null;
        boolean saved = false;
        try {
            conversationId = store.saveExchange(user.employeeId(), question, answer.reply(), answer.intent(),
                    chat == null ? null : chat.epoch());
            saved = true;
            if (chat != null) {
                memory.noteLater(user.employeeId(), chat.epoch()); // after the answer; nobody waits for it
            }
        } catch (DataAccessException | TransactionException e) {
            // Storage is optional for answering: the user still gets the reply.
            log.warn("history not saved employee={} error={}", user.employeeId(), e.getClass().getSimpleName());
        }
        log.info("chat channel={} employee={} role={} route={} intent={} tools={} sources={} saved={}", channel,
                user.employeeId(), user.role(), answer.route(), answer.intent(),
                answer.toolsUsed().isEmpty() ? "-" : String.join(",", answer.toolsUsed()), answer.sources().size(), saved);
        return new ChatResponse(answer.reply(), answer.intent(), conversationId, saved, answer.route(),
                answer.toolsUsed(), answer.sources());
    }
}
