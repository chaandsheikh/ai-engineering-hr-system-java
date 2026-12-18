package org.studyeasy.hrassistant.policy;

import java.util.List;

/** One rule, ready to be indexed: its text, its heading path ("4 > 4.3 > 4.3.2 London"), and where it applies. */
public record Chunk(
        String text,
        String path,
        String title,
        String section,
        Integer page,
        List<String> offices,
        boolean suspicious) {}
