package org.studyeasy.hrassistant.dto;

import java.util.List;
import java.util.UUID;

/** route is "rules", "claude" or "rules_fallback"; toolsUsed names the approved tools that ran. */
public record ChatResponse(
        String reply,
        String intent,
        UUID conversationId,
        boolean historySaved,
        String route,
        List<String> toolsUsed) {}
