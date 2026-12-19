package org.studyeasy.hrmcp;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The settings of the MCP server (MCP_PUBLIC_URL, MCP_SESSION_MINUTES, ...). */
@ConfigurationProperties(prefix = "mcp")
public record McpProperties(
        String publicUrl,
        String horillaPublicUrl,
        List<String> allowedHosts,
        List<String> allowedRedirects,
        int sessionMinutes,
        double toolTimeoutSeconds,
        int callsPerMinute,
        int maxInputBytes) {

    public McpProperties {
        allowedHosts = allowedHosts == null ? List.of() : List.copyOf(allowedHosts);
        allowedRedirects = allowedRedirects == null ? List.of() : List.copyOf(allowedRedirects);
        if (sessionMinutes < 5 || sessionMinutes > 55) {
            throw new IllegalStateException("MCP_SESSION_MINUTES must be 5 to 55: Horilla's own token lives 60 minutes");
        }
        if (toolTimeoutSeconds <= 0 || toolTimeoutSeconds > 30 || callsPerMinute < 1 || maxInputBytes < 2) {
            throw new IllegalStateException("MCP limits are out of range");
        }
    }

    /** The OAuth issuer: the address a client uses to reach this server, without a trailing slash. */
    public String issuer() {
        return publicUrl.replaceAll("/+$", "");
    }

    /** The one resource every token is made for (RFC 8707). */
    public String resource() {
        return issuer() + "/mcp";
    }
}
