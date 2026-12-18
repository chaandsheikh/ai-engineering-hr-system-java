package org.studyeasy.hrassistant.actions;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Phase 6 settings (docs/ACTIONS.md). cardMinutes: how long a confirm card is valid. leaseSeconds: how long one run of
 * an action's graph holds its lease, in case the process stops in the middle. checkpoints: "postgres" (the default;
 * the pauses survive a restart) or "memory" (the unit tests only).
 */
@ConfigurationProperties(prefix = "assistant.actions")
public record ActionSettings(int cardMinutes, double leaseSeconds, String checkpoints) {

    public ActionSettings {
        if (cardMinutes < 1 || cardMinutes > 60) {
            throw new IllegalStateException("ACTION_CARD_MINUTES must be 1 to 60");
        }
        if (leaseSeconds <= 0) {
            throw new IllegalStateException("ACTION_LEASE_SECONDS must be more than 0");
        }
        if (!"postgres".equals(checkpoints) && !"memory".equals(checkpoints)) {
            throw new IllegalStateException("ACTION_CHECKPOINTS must be postgres or memory");
        }
    }
}
