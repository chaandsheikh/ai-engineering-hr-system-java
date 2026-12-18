package org.studyeasy.hrassistant.history;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MessageRepository extends JpaRepository<Message, Long> {

    List<Message> findTop50ByConversationIdOrderByCreatedAtDescIdDesc(UUID conversationId);
}
