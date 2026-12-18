package org.studyeasy.hrassistant.policy;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings of the policy documents (Phase 3). Files and search models live in named volumes. */
@ConfigurationProperties(prefix = "assistant.policy")
public record PolicySettings(
        String filesDir,
        String modelCache,
        int modelThreads,
        boolean preload,
        int maxBytes,
        double minScore,
        int topK,
        boolean worker,
        int parseHeapMb,
        int parseTimeoutSeconds) {

    public PolicySettings {
        if (topK < 3 || topK > 5) {
            throw new IllegalStateException("POLICY_TOP_K must be between 3 and 5");
        }
    }
}
