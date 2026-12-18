package org.studyeasy.hrassistant.memory;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.studyeasy.hrassistant.assistant.IntentDetector;

/**
 * Claude proposes the notes; this code accepts them. What does not fit the shape, or was not said by the employee,
 * is dropped. Claude cannot remove a date by forgetting it: it has to name the one that was corrected.
 */
public final class NotesRules {

    /** What Claude's save_notes call carries. Any part may be missing. */
    public record Proposal(
            String topic,
            List<String> options,
            @JsonProperty("new_facts") List<String> newFacts,
            @JsonProperty("corrected_facts") List<String> correctedFacts) {}

    // HR data and rules are always read again, so they are never noted, even when the employee says them.
    private static final Pattern NEVER_NOTED = Pattern.compile(
            "\\b(left|remain\\w*|balance|entitle\\w*|polic(y|ies)|allowance|salar\\w*|pay|paid|bonus|manager|rules?)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CAPITAL = Pattern.compile("\\b[A-Z][a-z]+");

    private NotesRules() {}

    /** The next state. {@code said} is the employee's own words of the new messages. */
    public static State merge(State old, Proposal raw, String said) {
        if (raw == null) {
            return old;
        }
        said = String.join("\n", said, String.join("\n", noted(old)));
        String topic = fits(raw.topic(), said) ? ChatContext.inert(raw.topic().strip()) : "";
        List<String> options = new ArrayList<>();
        for (String option : orEmpty(raw.options())) {
            if (fits(option, said)) {
                options.add(ChatContext.inert(option.strip()));
            }
        }
        if (topic.isEmpty() && options.isEmpty()) {
            topic = old.topic();
            options = new ArrayList<>(old.options());
        }
        List<String> corrected = orEmpty(raw.correctedFacts());
        List<String> facts = new ArrayList<>(old.facts().stream().filter(f -> !corrected.contains(f)).toList());
        for (String fact : orEmpty(raw.newFacts())) {
            if (fits(fact, said) && !facts.contains(ChatContext.inert(fact.strip()))) {
                facts.add(ChatContext.inert(fact.strip()));
            }
        }
        options = options.subList(0, Math.min(options.size(), ChatContext.MAX_OPTIONS));
        facts = new ArrayList<>(facts.subList(Math.max(0, facts.size() - ChatContext.MAX_FACTS), facts.size()));
        State state = new State(topic, options, facts);
        while (size(state) > ChatContext.MAX_STATE_BYTES && !state.facts().isEmpty()) {
            state = new State(state.topic(), state.options(), state.facts().subList(1, state.facts().size()));
        }
        return state;
    }

    private static boolean fits(String text, String said) {
        if (text == null || text.strip().isEmpty() || text.strip().length() > ChatContext.MAX_TEXT) {
            return false;
        }
        if (IntentDetector.STEERING.matcher(text).find() || NEVER_NOTED.matcher(text).find()) {
            return false;
        }
        // A capital in the middle is a name: it has to be the employee's word. Days and months are checked as
        // figures, wherever they stand.
        String lower = said.toLowerCase(Locale.ROOT);
        Matcher m = CAPITAL.matcher(text);
        while (m.find()) {
            if (m.start() > 0 && !Pattern.compile("\\b" + Pattern.quote(m.group().toLowerCase(Locale.ROOT)) + "\\b")
                    .matcher(lower).find()) {
                return false;
            }
        }
        return Figures.allSaid(Figures.of(text), said);
    }

    private static List<String> noted(State state) {
        // What was already accepted from earlier messages, so that a new note may build on it.
        List<String> all = new ArrayList<>(List.of(state.topic()));
        all.addAll(state.facts());
        all.addAll(state.options());
        return all;
    }

    private static List<String> orEmpty(List<String> list) {
        return list == null ? List.of() : list;
    }

    private static int size(State state) {
        return state.json().getBytes(StandardCharsets.UTF_8).length;
    }
}
