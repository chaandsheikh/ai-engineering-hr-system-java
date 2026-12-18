package org.studyeasy.hrassistant.web;

import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.studyeasy.hrassistant.auth.AuthInterceptor;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.dto.HistoryMessage;
import org.studyeasy.hrassistant.dto.HistoryResponse;
import org.studyeasy.hrassistant.history.ConversationStore;
import org.studyeasy.hrassistant.memory.MemoryStore;

@RestController
public class ConversationController {

    private static final Logger log = LoggerFactory.getLogger(ConversationController.class);

    private final ConversationStore store;
    private final MemoryStore memory;

    public ConversationController(ConversationStore store, MemoryStore memory) {
        this.store = store;
        this.memory = memory;
    }

    /** The caller's own latest conversation. There is no id parameter to tamper with. */
    @GetMapping("/v1/conversations/current")
    public HistoryResponse current(@RequestAttribute(AuthInterceptor.USER) CurrentUser user) {
        try {
            ConversationStore.Recent recent = store.recentMessages(user.employeeId());
            List<HistoryMessage> messages = recent.messages().stream()
                    .map(m -> new HistoryMessage(m.getRole(), m.getContent(), m.getCreatedAt())).toList();
            return new HistoryResponse(recent.conversationId(), messages);
        } catch (DataAccessException | TransactionException e) {
            log.warn("history unavailable employee={} error={}", user.employeeId(), e.getClass().getSimpleName());
            throw new ApiException(503, "History is not available right now.");
        }
    }

    /** Delete the caller's own chat history. */
    @DeleteMapping("/v1/conversations/current")
    public Map<String, Boolean> clear(@RequestAttribute(AuthInterceptor.USER) CurrentUser user) {
        try {
            store.clear(user.employeeId());
            return Map.of("cleared", true);
        } catch (DataAccessException | TransactionException e) {
            log.warn("clear failed employee={} error={}", user.employeeId(), e.getClass().getSimpleName());
            throw new ApiException(503, "The chat could not be cleared.");
        }
    }

    /** Logout: forget the caller's own chat. The saved messages stay in their history. */
    @PostMapping("/v1/conversations/forget")
    public Map<String, Boolean> forget(@RequestAttribute(AuthInterceptor.USER) CurrentUser user) {
        try {
            memory.forget(user.employeeId());
            return Map.of("forgotten", true);
        } catch (DataAccessException | TransactionException e) {
            log.warn("forget failed employee={} error={}", user.employeeId(), e.getClass().getSimpleName());
            throw new ApiException(503, "The chat could not be forgotten.");
        }
    }
}
