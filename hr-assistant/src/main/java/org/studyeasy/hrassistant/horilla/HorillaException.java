package org.studyeasy.hrassistant.horilla;

/** Base class. The message is safe to show to the user. */
public class HorillaException extends RuntimeException {

    public HorillaException(String message) {
        super(message);
    }

    /** Horilla rejected the token (missing, invalid, expired, revoked, inactive user). */
    public static class NotSignedIn extends HorillaException {
        public NotSignedIn(String message) {
            super(message);
        }
    }

    /** The token is valid, but Horilla's permissions refuse this data. */
    public static class NotAllowed extends HorillaException {
        public NotAllowed(String message) {
            super(message);
        }
    }

    public static class NotFound extends HorillaException {
        public NotFound(String message) {
            super(message);
        }
    }

    /** Horilla did not answer in time, could not be reached, or failed. */
    public static class Unavailable extends HorillaException {
        public Unavailable(String message) {
            super(message);
        }
    }
}
