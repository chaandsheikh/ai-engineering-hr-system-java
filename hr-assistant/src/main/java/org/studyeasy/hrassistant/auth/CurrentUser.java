package org.studyeasy.hrassistant.auth;

import java.util.Map;

/**
 * Who is asking, as Horilla says. The token is forwarded to Horilla only:
 * it is never logged, stored, returned, or shown to the model.
 */
public record CurrentUser(int employeeId, String name, String role, Map<String, Boolean> permissions, String token) {

    public String firstName() {
        return name == null || name.isBlank() ? "" : name.trim().split("\\s+")[0];
    }

    @Override
    public String toString() {
        return "CurrentUser[employeeId=" + employeeId + ", role=" + role + "]";
    }
}
