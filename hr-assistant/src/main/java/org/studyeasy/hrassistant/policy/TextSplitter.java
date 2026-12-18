package org.studyeasy.hrassistant.policy;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a long rule at paragraph, line and word breaks into pieces of at most 900 characters with 100
 * characters of overlap. The same steps as LangChain's RecursiveCharacterTextSplitter, which the Python
 * assistant uses, so both split a long rule in the same places.
 */
final class TextSplitter {

    static final int CHUNK_SIZE = 900;
    static final int OVERLAP = 100;
    private static final List<String> SEPARATORS = List.of("\n\n", "\n", " ", "");

    private TextSplitter() {}

    static List<String> split(String text) {
        return split(text, SEPARATORS);
    }

    private static List<String> split(String text, List<String> separators) {
        String separator = separators.get(separators.size() - 1);
        List<String> next = List.of();
        for (int i = 0; i < separators.size(); i++) {
            String candidate = separators.get(i);
            if (candidate.isEmpty()) {
                separator = candidate;
                break;
            }
            if (text.contains(candidate)) {
                separator = candidate;
                next = separators.subList(i + 1, separators.size());
                break;
            }
        }
        List<String> out = new ArrayList<>();
        List<String> small = new ArrayList<>();
        for (String piece : pieces(text, separator)) {
            if (piece.length() < CHUNK_SIZE) {
                small.add(piece);
                continue;
            }
            if (!small.isEmpty()) {
                out.addAll(merge(small));
                small = new ArrayList<>();
            }
            if (next.isEmpty()) {
                out.add(piece);
            } else {
                out.addAll(split(piece, next));
            }
        }
        if (!small.isEmpty()) {
            out.addAll(merge(small));
        }
        return out;
    }

    /** Cuts at every separator and keeps the separator at the start of the piece that follows it. */
    private static List<String> pieces(String text, String separator) {
        List<String> parts = new ArrayList<>();
        if (separator.isEmpty()) {
            text.codePoints().forEach(c -> parts.add(new String(Character.toChars(c))));
            return parts;
        }
        int at = text.indexOf(separator);
        if (at < 0) {
            parts.add(text);
            return parts;
        }
        parts.add(text.substring(0, at));
        while (at >= 0) {
            int next = text.indexOf(separator, at + separator.length());
            parts.add(next < 0 ? text.substring(at) : text.substring(at, next));
            at = next;
        }
        parts.removeIf(String::isEmpty);
        return parts;
    }

    private static List<String> merge(List<String> pieces) {
        List<String> docs = new ArrayList<>();
        List<String> current = new ArrayList<>();
        int total = 0;
        for (String piece : pieces) {
            int length = piece.length();
            if (total + length > CHUNK_SIZE) {
                if (!current.isEmpty()) {
                    add(docs, current);
                    while (total > OVERLAP || (total + length > CHUNK_SIZE && total > 0)) {
                        total -= current.get(0).length();
                        current.remove(0);
                    }
                }
            }
            current.add(piece);
            total += length;
        }
        add(docs, current);
        return docs;
    }

    private static void add(List<String> docs, List<String> current) {
        String text = String.join("", current).strip();
        if (!text.isEmpty()) {
            docs.add(text);
        }
    }
}
