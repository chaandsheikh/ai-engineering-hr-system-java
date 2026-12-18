package org.studyeasy.hrassistant.history;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ConversationRepository extends JpaRepository<Conversation, UUID> {

    Optional<Conversation> findFirstByHorillaEmployeeIdOrderByUpdatedAtDesc(int horillaEmployeeId);

    /** Everything this person said to the assistant; the messages go with their conversation. */
    @Modifying
    @Query("delete from Conversation c where c.horillaEmployeeId = :employeeId")
    int deleteAllOf(int employeeId);

    /** Conversations that are old and have no message left. */
    @Modifying
    @Query("delete from Conversation c where c.updatedAt < :cutoff "
            + "and not exists (select 1 from Message m where m.conversationId = c.id)")
    int deleteEmptyOlderThan(Instant cutoff);
}
