package org.studyeasy.hrassistant.assistant;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.dto.Source;
import org.studyeasy.hrassistant.policy.PolicySearcher;
import org.studyeasy.hrassistant.policy.PolicySearcher.Found;
import org.studyeasy.hrassistant.policy.PolicySearcher.Hit;

/**
 * Policy answers without Claude: the best matching rule, word for word, or "I can't find that". Stricter than
 * with Claude, because nothing checks that the rule really answers the question.
 */
@Component
public class PolicyAnswers {


    /** Without Claude a rule is quoted only when the reranker is this sure (docs/RAG.md). */
    static final double VERBATIM_MIN_SCORE = 1.0;
    public static final String SEARCH = "search_hr_policies";

    private final PolicySearcher policies;

    public PolicyAnswers(PolicySearcher policies) {
        this.policies = policies;
    }

    public Answer answer(CurrentUser user, String message) {
        List<String> used = List.of(SEARCH);
        Found found;
        try {
            found = policies.search(user, message);
        } catch (PolicySearcher.Unavailable e) {
            return new Answer(Replies.POLICY_UNAVAILABLE, "policy", "rules", used);
        }
        for (Hit hit : found.hits()) {
            if (hit.score() >= VERBATIM_MIN_SCORE && !hit.suspicious()) {
                String text = Replies.policyQuote(hit.document(), hit.version(), hit.section(), hit.text());
                return new Answer(text, "policy", "rules", used, List.of(sourceOf(hit)));
            }
        }
        return new Answer(nothingFound(found), "policy", "rules", used);
    }

    /** What to say when no rule answers: the office is not covered, or simply nothing was found. */
    public static String nothingFound(Found found) {
        if (found != null && found.officeNotCovered()) {
            return Replies.officeNotCovered(found.reader().office());
        }
        return Replies.POLICY_NOT_FOUND;
    }

    private static final Pattern NUMBER_PREFIX = Pattern.compile("^[\\d.]+\\s*");

    /** What the panel shows under the answer, from the rule we retrieved ourselves. */
    public static Source sourceOf(Hit hit) {
        String[] parts = hit.path().split(" > ");
        String[] names = new String[parts.length];
        for (int i = 0; i < parts.length; i++) {
            names[i] = NUMBER_PREFIX.matcher(parts[i]).replaceFirst("");
        }
        // "4.3.3 Berlin (Germany)" says little alone: show "Carry-over of annual leave: Berlin ...".
        boolean deep = names.length > 1 && !names[names.length - 1].isEmpty() && hit.section() != null
                && hit.section().chars().filter(c -> c == '.').count() > 1;
        String title = deep ? names[names.length - 2] + ": " + names[names.length - 1] : hit.title();
        return new Source(hit.document(), hit.version(), hit.section(), title);
    }

}
