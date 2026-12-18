package org.studyeasy.hrassistant.actions;

import java.time.LocalDate;

/** What Claude proposes. kind is "request" or "cancel"; for a cancel only the start date matters. */
public record Proposal(String kind, LocalDate startDate, LocalDate endDate, String leaveType, String reason) {}
