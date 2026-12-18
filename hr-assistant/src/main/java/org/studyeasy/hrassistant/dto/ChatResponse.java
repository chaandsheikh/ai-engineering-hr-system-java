package org.studyeasy.hrassistant.dto;

import java.util.List;
import java.util.UUID;

/**
 * route is "rules", "claude" or "rules_fallback"; toolsUsed names the approved tools that ran; sources are the policy
 * sections the answer rests on (empty for an answer that is not about a policy).
 */
public record ChatResponse(
        String reply,
        String intent,
        UUID conversationId,
        boolean historySaved,
        String route,
        List<String> toolsUsed,
        List<Source> sources) {}
