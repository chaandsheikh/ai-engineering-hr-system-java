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

    @Modifying
    @Query("delete from Conversation c where c.updatedAt < :cutoff")
    int deleteOlderThan(Instant cutoff);
}
