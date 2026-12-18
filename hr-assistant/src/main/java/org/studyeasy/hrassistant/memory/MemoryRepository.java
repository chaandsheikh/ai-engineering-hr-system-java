package org.studyeasy.hrassistant.memory;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/** Every query names the employee id, which always comes from the verified login. */
public interface MemoryRepository extends JpaRepository<MemoryRow, Integer> {

    /** A first row starts after everything saved before it. Two questions at once both succeed. */
    @Modifying
    @Query(nativeQuery = true, value = "INSERT INTO chat_memory (horilla_employee_id, state, summary, starts_after, "
            + "noted_to, epoch, version, last_active) VALUES (:id, '{}', '', :last, :last, 1, 1, :now) "
            + "ON CONFLICT DO NOTHING")
    void insertIfMissing(int id, long last, Instant now);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from MemoryRow r where r.employeeId = :id")
    Optional<MemoryRow> lockById(int id);

    /** False if the row changed since it was read: someone else's notes are not overwritten. */
    @Modifying
    @Query("update MemoryRow r set r.state = :state, r.summary = :summary, r.notedTo = :notedTo, "
            + "r.version = :version + 1 where r.employeeId = :id and r.epoch = :epoch and r.version = :version")
    int saveNotes(int id, int epoch, int version, String state, String summary, long notedTo);

    /** Every chat quiet since the cutoff and not yet empty. A quiet chat is also emptied when it is next read. */
    @Modifying
    @Query(nativeQuery = true, value = "UPDATE chat_memory SET state = '{}', summary = '', epoch = epoch + 1, "
            + "starts_after = (SELECT COALESCE(MAX(m.id), 0) FROM message m JOIN conversation c "
            + "ON c.id = m.conversation_id WHERE c.horilla_employee_id = chat_memory.horilla_employee_id) "
            + "WHERE last_active < :cutoff AND (state <> '{}' OR summary <> '')")
    int forgetQuiet(Instant cutoff);
}
