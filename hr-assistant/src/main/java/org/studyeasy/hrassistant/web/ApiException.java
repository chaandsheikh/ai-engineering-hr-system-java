package org.studyeasy.hrassistant.web;

/** An error with the HTTP status and the "detail" the client gets back. */
public class ApiException extends RuntimeException {

    private final int status;
    private final Object detail;

    public ApiException(int status, Object detail) {
        super(String.valueOf(detail));
        this.status = status;
        this.detail = detail;
    }

    public int status() {
        return status;
    }

    public Object detail() {
        return detail;
    }
}
