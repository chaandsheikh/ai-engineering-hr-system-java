package org.studyeasy.hrassistant.dto;

/** One policy section an answer rests on, built by our code from what it retrieved: never by Claude. */
public record Source(String document, String version, String section, String title) {}
