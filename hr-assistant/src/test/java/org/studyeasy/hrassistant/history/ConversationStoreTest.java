package org.studyeasy.hrassistant.history;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.studyeasy.hrassistant.support.ApiTest;

/** The real Flyway migration and the real queries, on H2 (the live check uses PostgreSQL). */
class ConversationStoreTest extends ApiTest {

    @Autowired
    ConversationStore store;
    @Autowired
    ConversationRepository conversations;

    @Test
    void anExchangeIsStoredInOneConversationAndReadBackInOrder() {
        UUID first = store.saveExchange(9001, "hello", "Hello Maya!", "greeting");
        UUID second = store.saveExchange(9001, "my leave balance", "You have 12 days", "my_leave_balance");
        assertThat(second).isEqualTo(first);

        var recent = store.recentMessages(9001);
        assertThat(recent.conversationId()).isEqualTo(first);
        assertThat(recent.messages()).extracting(Message::getRole).containsExactly("user", "assistant", "user", "assistant");
        assertThat(recent.messages()).extracting(Message::getContent)
                .containsExactly("hello", "Hello Maya!", "my leave balance", "You have 12 days");
    }

    @Test
    void oneEmployeeNeverSeesAnotherEmployeesConversation() {
        store.saveExchange(9002, "private question", "private answer", "unknown");
        var other = store.recentMessages(9003);
        assertThat(other.conversationId()).isNull();
        assertThat(other.messages()).isEmpty();
    }

    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void purgeRemovesMessagesByTheirOwnDateAndThenEmptyConversations() {
        UUID chat = store.saveExchange(9004, "old question", "old answer", "unknown");
        store.saveExchange(9004, "new question", "new answer", "unknown");
        UUID quiet = store.saveExchange(9006, "old", "old", "unknown");
        UUID fresh = store.saveExchange(9005, "new", "new", "unknown");
        // Age the first two messages of the first chat, and everything of the second, by 40 days.
        jdbc.update("update message set created_at = ? where content in ('old question', 'old answer', 'old')",
                java.sql.Timestamp.from(Instant.now().minus(40, ChronoUnit.DAYS)));
        jdbc.update("update conversation set updated_at = ? where id = ?",
                java.sql.Timestamp.from(Instant.now().minus(40, ChronoUnit.DAYS)), quiet);

        assertThat(store.purgeOlderThan(30)).isEqualTo(4);
        // A chat in daily use is trimmed message by message and stays.
        assertThat(store.recentMessages(9004).conversationId()).isEqualTo(chat);
        assertThat(store.recentMessages(9004).messages()).extracting(Message::getContent)
                .containsExactly("new question", "new answer");
        // A conversation with nothing left goes too.
        assertThat(store.recentMessages(9006).messages()).isEmpty();
        assertThat(conversations.findById(quiet)).isEmpty();
        assertThat(store.recentMessages(9005).conversationId()).isEqualTo(fresh);
    }
}
