package org.studyeasy.hrassistant.assistant;

import java.util.List;
import org.studyeasy.hrassistant.dto.Source;

/** What one question produced. route: "rules", "claude" or "rules_fallback". sources: the policy sections it rests on. */
public record Answer(String reply, String intent, String route, List<String> toolsUsed, List<Source> sources) {

    public Answer(String reply, String intent, String route, List<String> toolsUsed) {
        this(reply, intent, route, toolsUsed, List.of());
    }

    public static Answer rules(String reply, String intent) {
        return new Answer(reply, intent, "rules", List.of());
    }

    public static Answer rules(String reply, String intent, List<String> tools) {
        return new Answer(reply, intent, "rules", tools);
    }

    public Answer withRoute(String newRoute) {
        return new Answer(reply, intent, newRoute, toolsUsed, sources);
    }
}
