package org.studyeasy.hrassistant.config;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Every setting of the assistant. The values come from application.yml, which reads the
 * environment variables (HORILLA_BASE_URL, ASSISTANT_SHARED_SECRET, ...).
 */
@ConfigurationProperties(prefix = "assistant")
public record AssistantProperties(
        String sharedSecret,
        String databaseUrl,
        String horillaBaseUrl,
        String horillaHostHeader,
        int requestTimeoutSeconds,
        int retentionDays,
        int contextTokenBudget,
        int chatQuietMinutes,
        Claude claude,
        Voice voice) {

    public record Claude(
            boolean enabled,
            String apiKey,
            String model,
            String effort,
            int maxTokens,
            int maxRounds,
            double deadlineSeconds) {

        /** Claude is used only when it is switched on AND a key is set. */
        public boolean active() {
            return enabled && apiKey != null && !apiKey.isBlank();
        }

        @Override
        public String toString() {
            return "Claude[model=" + model + ", enabled=" + enabled + ", apiKey=***]";
        }
    }

    public record Voice(
            boolean enabled, String speechUrl, int maxBytes, double maxSeconds, double timeoutSeconds) {}

    /** Stops the start-up with one plain list of what is missing or wrong. */
    public AssistantProperties {
        List<String> problems = new ArrayList<>();
        if (sharedSecret == null || sharedSecret.length() < 32) {
            problems.add("ASSISTANT_SHARED_SECRET (at least 32 characters)");
        }
        if (databaseUrl == null || databaseUrl.isBlank()) {
            problems.add("ASSISTANT_DATABASE_URL (required)");
        }
        if (retentionDays < 1) {
            problems.add("RETENTION_DAYS (1 or more)");
        }
        if (contextTokenBudget < 1000) {
            problems.add("CONTEXT_TOKEN_BUDGET (1000 or more)");
        }
        if (chatQuietMinutes < 1) {
            problems.add("CHAT_QUIET_MINUTES (1 or more)");
        }
        if (voice != null && (voice.maxBytes() <= 0 || voice.maxBytes() > 10_000_000)) {
            problems.add("VOICE_MAX_BYTES (1 to 10000000)");
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException(
                    "hr-assistant configuration is incomplete: " + String.join(", ", problems));
        }
    }

    /** Never print the secret. */
    @Override
    public String toString() {
        return "AssistantProperties[horillaBaseUrl=" + horillaBaseUrl + ", claude=" + claude
                + ", voice=" + voice + ", secrets=***]";
    }
}
