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

/** The one path for a question, typed or spoken: answer it, then save the text of the exchange. */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final AssistantService assistant;
    private final ConversationStore store;

    public ChatService(AssistantService assistant, ConversationStore store) {
        this.assistant = assistant;
        this.store = store;
    }

    public ChatResponse answerAndSave(CurrentUser user, String question, String channel) {
        // Horilla errors (not signed in, unavailable) travel up and become 401 or 503.
        Answer answer = assistant.answer(user, question);

        java.util.UUID conversationId = null;
        boolean saved = false;
        try {
            conversationId = store.saveExchange(user.employeeId(), question, answer.reply(), answer.intent());
            saved = true;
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
