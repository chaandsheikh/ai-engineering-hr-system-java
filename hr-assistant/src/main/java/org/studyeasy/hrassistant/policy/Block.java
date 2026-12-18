package org.studyeasy.hrassistant.policy;

/** One piece of a document as read: a heading, a paragraph (text) or a table. */
public record Block(String kind, String text, int level, String number, Integer page) {

    public static final String HEADING = "heading";
    public static final String TEXT = "text";
    public static final String TABLE = "table";

    public static Block text(String text, Integer page) {
        return new Block(TEXT, text, 0, null, page);
    }

    public Block withText(String newText) {
        return new Block(kind, newText, level, number, page);
    }

    public boolean isHeading() {
        return kind.equals(HEADING);
    }
}
