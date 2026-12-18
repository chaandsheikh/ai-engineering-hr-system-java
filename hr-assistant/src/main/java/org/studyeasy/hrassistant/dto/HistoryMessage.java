package org.studyeasy.hrassistant.dto;

import java.time.Instant;

public record HistoryMessage(String role, String content, Instant createdAt) {}
