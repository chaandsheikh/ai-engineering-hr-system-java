package org.studyeasy.hrassistant.history;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.config.AssistantProperties;

/** Deletes conversations older than RETENTION_DAYS (30 by default), once a day. */
@Component
public class RetentionPurge {

    private static final Logger log = LoggerFactory.getLogger(RetentionPurge.class);

    private final ConversationStore store;
    private final AssistantProperties props;

    public RetentionPurge(ConversationStore store, AssistantProperties props) {
        this.store = store;
        this.props = props;
    }

    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "P1D")
    public void purge() {
        try {
            int removed = store.purgeOlderThan(props.retentionDays());
            log.info("retention removed={} older_than_days={}", removed, props.retentionDays());
        } catch (RuntimeException e) {
            log.warn("retention purge failed error={}", e.getClass().getSimpleName());
        }
    }
}
