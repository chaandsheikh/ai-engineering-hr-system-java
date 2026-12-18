package org.studyeasy.hrassistant.speech;

/** A voice request that cannot be answered. The code is stable and safe to show; the bridge reads it. */
public class SpeechException extends RuntimeException {

    public static final String UNAVAILABLE = "Voice input is not available right now. Please type your question.";

    private final int status;
    private final String code;

    public SpeechException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static SpeechException tooLarge(String message) {
        return new SpeechException(413, "too_large", message);
    }

    public static SpeechException tooLong(String message) {
        return new SpeechException(413, "too_long", message);
    }

    public static SpeechException unsupported(String message) {
        return new SpeechException(415, "unsupported_format", message);
    }

    public static SpeechException unavailable(String message) {
        return new SpeechException(503, "transcription_unavailable", message);
    }
}
