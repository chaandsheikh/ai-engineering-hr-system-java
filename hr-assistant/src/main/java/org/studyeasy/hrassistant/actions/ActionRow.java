package org.studyeasy.hrassistant.actions;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of {@code action_request}: one action, from the first message to the end. args and card are JSON text.
 * status: open, confirmed, sending, waiting, done, declined, superseded, failed.
 */
public record ActionRow(UUID threadId, String kind, int actor, Integer horillaRequestId, String args, String argsHash,
                        UUID cardId, String card, Instant cardExpiresAt, String status, UUID requestKey,
                        Instant leaseUntil) {}
