package org.studyeasy.hrassistant.web;

import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.studyeasy.hrassistant.horilla.HorillaException;
import org.studyeasy.hrassistant.speech.SpeechException;

/** Every error leaves as {"detail": ...}, the same shape as the Python assistant. */
@RestControllerAdvice
public class ApiErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiErrorHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Map<String, Object>> api(ApiException e) {
        return ResponseEntity.status(e.status()).body(Map.of("detail", e.detail()));
    }

    /** Voice refusals carry a code the bridge reads: {"detail": {"code": ..., "message": ...}}. */
    @ExceptionHandler(SpeechException.class)
    ResponseEntity<Map<String, Object>> speech(SpeechException e) {
        return ResponseEntity.status(e.status())
                .body(Map.of("detail", Map.of("code", e.code(), "message", e.getMessage())));
    }

    @ExceptionHandler(HorillaException.NotSignedIn.class)
    ResponseEntity<Map<String, Object>> notSignedIn(HorillaException.NotSignedIn e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("detail", e.getMessage()));
    }

    @ExceptionHandler(HorillaException.class)
    ResponseEntity<Map<String, Object>> horilla(HorillaException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("detail", e.getMessage()));
    }

    /** A bad body: unknown field, empty or too long message, broken JSON. */
    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ResponseEntity<Map<String, Object>> invalid(Exception e) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT)
                .body(Map.of("detail", List.of("The request body is not valid: send {\"message\": \"...\"} "
                        + "with 1 to 2000 characters and no other field.")));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String, Object>> unexpected(Exception e) {
        // Spring's own web errors (404, 405, 415 ...) keep their status.
        if (e instanceof ErrorResponse web) {
            HttpStatus status = HttpStatus.resolve(web.getStatusCode().value());
            return ResponseEntity.status(web.getStatusCode())
                    .body(Map.of("detail", status == null ? "Error" : status.getReasonPhrase()));
        }
        log.error("unexpected error type={}", e.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("detail", "Internal Server Error"));
    }
}
