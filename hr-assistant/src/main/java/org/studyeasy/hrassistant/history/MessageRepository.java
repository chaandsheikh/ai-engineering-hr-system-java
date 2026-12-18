package org.studyeasy.hrassistant.history;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface MessageRepository extends JpaRepository<Message, Long> {

    List<Message> findTop50ByConversationIdOrderByCreatedAtDescIdDesc(UUID conversationId);

    /** The newest id among all the employee's messages, 0 without one. */
    @Query("select coalesce(max(m.id), 0) from Message m, Conversation c "
            + "where c.id = m.conversationId and c.horillaEmployeeId = :employeeId")
    long lastIdOf(int employeeId);

    /** The employee's newest messages after this id, newest first. */
    @Query("select m from Message m, Conversation c where c.id = m.conversationId "
            + "and c.horillaEmployeeId = :employeeId and m.id > :after order by m.id desc")
    List<Message> newestAfter(int employeeId, long after, Limit limit);

    /** Messages by their own date, so that a chat in daily use is trimmed too. */
    @Modifying
    @Query("delete from Message m where m.createdAt < :cutoff")
    int deleteOlderThan(Instant cutoff);
}
