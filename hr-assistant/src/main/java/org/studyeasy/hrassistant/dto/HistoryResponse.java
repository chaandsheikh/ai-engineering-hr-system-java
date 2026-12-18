package org.studyeasy.hrassistant.dto;

import java.util.List;
import java.util.UUID;

public record HistoryResponse(UUID conversationId, List<HistoryMessage> messages) {}
