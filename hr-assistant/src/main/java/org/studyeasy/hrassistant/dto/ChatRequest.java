package org.studyeasy.hrassistant.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The only thing a client may send. Any other field is refused (422), so no one can smuggle in an employee id. */
public record ChatRequest(@NotNull @Size(min = 1, max = 2000) String message) {

    /** Frameworks log request objects at DEBUG: the question must not appear there. */
    @Override
    public String toString() {
        return "ChatRequest[message=***]";
    }
}
