package org.studyeasy.hrassistant.history;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.memory.MemoryStore;

/**
 * Runs by itself: every minute it forgets the chats that were quiet too long; at start-up and then every hour it
 * deletes saved messages older than RETENTION_DAYS (30 by default).
 */
@Component
public class Cleanup {

    private static final Logger log = LoggerFactory.getLogger(Cleanup.class);

    private final ConversationStore store;
    private final MemoryStore memory;
    private final AssistantProperties props;
    private int minute;
    private boolean purgeDue = true;

    public Cleanup(ConversationStore store, MemoryStore memory, AssistantProperties props) {
        this.store = store;
        this.memory = memory;
        this.props = props;
    }

    @Scheduled(initialDelayString = "PT0S", fixedDelayString = "PT1M")
    public void run() {
        purgeDue = purgeDue || minute % 60 == 0;
        try {
            once(purgeDue);
            purgeDue = false;
        } catch (RuntimeException e) { // the database may be away: try again in a minute
            log.warn("cleanup failed error={}", e.getClass().getSimpleName());
        }
        minute++;
    }

    /** One round: forget the quiet chats and, when asked, delete the old messages. */
    public void once(boolean purge) {
        int forgotten = memory.forgetQuiet();
        int removed = purge ? store.purgeOlderThan(props.retentionDays()) : 0;
        if (forgotten > 0 || removed > 0) {
            log.info("cleanup chats_forgotten={} messages_deleted={}", forgotten, removed);
        }
    }
}
