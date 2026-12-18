package org.studyeasy.hrassistant.speech;

public record Transcript(String text, double durationS, int decodeMs, int transcribeMs) {}
