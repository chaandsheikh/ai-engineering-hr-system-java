package org.studyeasy.hrassistant.memory;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/**
 * The notes of one chat: what the employee is asking about, the options in the order they gave them, and the dates,
 * numbers and decisions they said. Never a balance, a rule or anything about another person (see {@link NotesRules}).
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record State(String topic, List<String> options, List<String> facts) {

    public static final State EMPTY = new State("", List.of(), List.of());
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public State {
        topic = topic == null ? "" : topic;
        options = options == null ? List.of() : List.copyOf(options);
        facts = facts == null ? List.of() : List.copyOf(facts);
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isEmpty() {
        return topic.isEmpty() && options.isEmpty() && facts.isEmpty();
    }

    /** What is stored: empty parts are left out, so an empty state is {}. */
    public String json() {
        return JSON.writeValueAsString(this);
    }

    public static State parse(String json) {
        return json == null || json.isBlank() ? EMPTY : JSON.readValue(json, State.class);
    }
}
