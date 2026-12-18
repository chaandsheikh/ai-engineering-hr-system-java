package org.studyeasy.hrassistant.policy;

import java.util.List;
import java.util.Map;

/** What reading a file gives: the chunks, notes for the publisher, and details suggested from the text. */
public record ParseResult(List<Chunk> chunks, List<String> warnings, Map<String, Object> suggested) {}
