package org.studyeasy.hrassistant.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * route is "rules", "claude" or "rules_fallback"; toolsUsed names the approved tools that ran; sources are the policy
 * sections the answer rests on (empty for an answer that is not about a policy). card (Phase 6) is the confirm card of
 * an action, with the exact details that will be sent, or null.
 */
public record ChatResponse(
        String reply,
        String intent,
        UUID conversationId,
        boolean historySaved,
        String route,
        List<String> toolsUsed,
        List<Source> sources,
        Map<String, Object> card) {}
