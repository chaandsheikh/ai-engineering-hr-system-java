package org.studyeasy.hrassistant.assistant;

import java.util.List;

/** What one question produced. route: "rules", "claude" or "rules_fallback". */
public record Answer(String reply, String intent, String route, List<String> toolsUsed) {

    public static Answer rules(String reply, String intent) {
        return new Answer(reply, intent, "rules", List.of());
    }

    public static Answer rules(String reply, String intent, List<String> tools) {
        return new Answer(reply, intent, "rules", tools);
    }

    public Answer withRoute(String newRoute) {
        return new Answer(reply, intent, newRoute, toolsUsed);
    }
}
