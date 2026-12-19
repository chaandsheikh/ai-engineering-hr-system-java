package org.studyeasy.hrmcp;

import java.util.List;

/** One sign-in, as a tool call needs it. The Horilla token never leaves this server and is never printed. */
public record McpSession(String clientId, int employeeId, String name, String role, String horillaToken,
                         String resource, List<String> scopes, long expiresAt) {

    @Override
    public String toString() {
        return "McpSession[employeeId=" + employeeId + ", clientId=" + clientId + "]";
    }
}
