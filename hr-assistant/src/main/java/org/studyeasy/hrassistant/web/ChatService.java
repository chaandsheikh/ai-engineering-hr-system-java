package org.studyeasy.hrassistant.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.studyeasy.hrassistant.actions.ActionRules;
import org.studyeasy.hrassistant.actions.ActionService;
import org.studyeasy.hrassistant.actions.ActionService.Reply;
import org.studyeasy.hrassistant.assistant.Answer;
import org.studyeasy.hrassistant.assistant.AssistantService;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.dto.ChatResponse;
import org.studyeasy.hrassistant.assistant.Replies;
import org.studyeasy.hrassistant.history.ConversationStore;
import org.studyeasy.hrassistant.horilla.HorillaException;
import org.studyeasy.hrassistant.memory.Chat;
import org.studyeasy.hrassistant.memory.MemoryService;

/** The one path for a question, typed or spoken: answer it, then save the text of the exchange. */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final AssistantService assistant;
    private final ConversationStore store;
    private final MemoryService memory;
    private final ActionService actions;

    public ChatService(AssistantService assistant, ConversationStore store, MemoryService memory, ActionService actions) {
        this.assistant = assistant;
        this.store = store;
        this.memory = memory;
        this.actions = actions;
    }

    /**
     * Phase 6: a request to act, or a short answer to an open card. Null: a question, which keeps its Phase 1 to 5
     * path. Without Claude, actions are simply not offered.
     */
    private Reply act(CurrentUser user, String question) {
        if (!actions.offered()) {
            return ActionRules.wantsAction(question) == null ? null : new Reply(Replies.READ_ONLY, "not_offered");
        }
        try {
            return actions.chat(user, question).orElse(null);
        } catch (ActionService.Busy e) {
            return new Reply("That card is being sent right now.", "busy");
        } catch (HorillaException e) {
            throw e; // not signed in (401) or Horilla down (503), as for every question
        } catch (DataAccessException | TransactionException | IllegalStateException e) {
            Throwable root = e;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            log.warn("actions unavailable employee={} error={} cause={}", user.employeeId(), e.getClass().getSimpleName(),
                    root.getClass().getSimpleName());
            return ActionRules.wantsAction(question) == null ? null : new Reply(
                    "Leave requests can't be made from here right now. Please use the Leave page in Horilla.", "unavailable");
        }
    }

    public ChatResponse answerAndSave(CurrentUser user, String question, String channel) {
        // What is remembered of this employee's chat, or nothing if it cannot be read in time.
        Chat chat = memory.recall(user.employeeId());
        // Horilla errors (not signed in, unavailable) travel up and become 401 or 503.
        Reply acted = act(user, question);
        Answer answer = acted != null ? new Answer(acted.reply(), "action_" + acted.outcome(), "action", java.util.List.of())
                : assistant.answer(user, question, chat);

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
                answer.toolsUsed(), answer.sources(), acted == null ? null : acted.card());
    }
}
