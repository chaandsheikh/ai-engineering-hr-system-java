package org.studyeasy.hrassistant.policy;

/** A file that cannot be used. The code and message are shown to the publisher. */
public class BadFile extends RuntimeException {

    private final String code;

    public BadFile(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
