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

    @Test
    void purgeRemovesOldConversationsAndTheirMessages() {
        UUID old = store.saveExchange(9004, "old", "old", "unknown");
        UUID fresh = store.saveExchange(9005, "new", "new", "unknown");
        // Age the first conversation by 40 days.
        Conversation c = conversations.findById(old).orElseThrow();
        org.springframework.test.util.ReflectionTestUtils.setField(c, "updatedAt", Instant.now().minus(40, ChronoUnit.DAYS));
        conversations.saveAndFlush(c);

        assertThat(store.purgeOlderThan(30)).isGreaterThanOrEqualTo(1);
        assertThat(store.recentMessages(9004).messages()).isEmpty();
        assertThat(store.recentMessages(9005).conversationId()).isEqualTo(fresh);
    }
}
