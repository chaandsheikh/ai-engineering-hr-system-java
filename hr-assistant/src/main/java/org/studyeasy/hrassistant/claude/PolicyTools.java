package org.studyeasy.hrassistant.claude;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.studyeasy.hrassistant.assistant.PolicyAnswers;
import org.studyeasy.hrassistant.assistant.Replies;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.policy.PolicySearcher;
import org.studyeasy.hrassistant.policy.PolicySearcher.Found;
import org.studyeasy.hrassistant.policy.PolicySearcher.Hit;
import org.studyeasy.hrassistant.policy.PolicyText;

/**
 * The one policy tool Claude may ask for, made fresh for each question and holding the signed-in user. Its only
 * parameter is the words to look for: who is asking, and so which documents they may read, is never Claude's
 * choice. Every rule it hands out gets a label (R1, R2 ...) so that the answer can cite it; our code keeps only
 * the labels it really handed out ({@link #cited}), and the reader sees the sources our code builds, not
 * Claude's own wording of them.
 */
public class PolicyTools {

    /** A second search may reword the first; more only spend the time the user is waiting. */
    static final int MAX_SEARCHES = 2;
    static final String MARKS_HELP = "Put the label of every result you rely on in square brackets right after "
            + "the sentence that uses it, for example [R1]. Use only these labels.";

    private static final Pattern MARK = Pattern.compile("\\s*\\[(R\\d+(?:\\s*,\\s*R\\d+)*)\\]");
    private static final Pattern TOOL_TAG = Pattern.compile("</?(?:\\w+:)?(?:invoke|function_calls|parameter)\\b[^>]*>");

    private final PolicySearcher policies;
    private final CurrentUser user;
    private final Map<String, Hit> handedOut = new LinkedHashMap<>();
    private final List<Found> searches = new ArrayList<>();
    private boolean used;
    private boolean refused;

    public PolicyTools(PolicySearcher policies, CurrentUser user) {
        this.policies = policies;
        this.user = user;
    }

    public boolean searched() {
        return used;
    }

    public boolean refused() {
        return refused;
    }

    public Found lastSearch() {
        return searches.isEmpty() ? null : searches.get(searches.size() - 1);
    }

    @Tool(name = PolicyAnswers.SEARCH, description = "Searches the company's current HR policies that apply to the "
            + "signed-in employee. Use for any question about a rule, benefit, entitlement or procedure. Write the "
            + "query in the words an HR policy handbook would use, short and without names: 'I broke my leg' -> "
            + "'sick leave reporting and evidence'; 'can I log on at 11?' -> 'core hours start time'.")
    public Map<String, Object> searchHrPolicies(
            @ToolParam(description = "The words to look for, 1 to 300 characters") String query) {
        if (query == null || query.isBlank() || query.length() > 300) {
            refused = true;
            return Map.of("error", "invalid_arguments", "message", "query must have 1 to 300 characters.");
        }
        if (searches.size() >= MAX_SEARCHES) {
            refused = true;
            return Map.of("error", "limit", "message", "Answer from the results you have.");
        }
        Found found;
        try {
            found = policies.search(user, query.strip());
        } catch (PolicySearcher.Unavailable e) {
            refused = true;
            return Map.of("error", "unavailable", "message", Replies.POLICY_UNAVAILABLE);
        }
        searches.add(found);
        used = true;
        Map<String, Object> data = new LinkedHashMap<>();
        // Text that reads like instructions to a model is flagged when the document is read. It is never shown to
        // Claude, not even as a search result: HR reviews the document instead (indirect prompt injection).
        List<Hit> shown = found.hits().stream().filter(h -> !h.suspicious()).toList();
        if (shown.isEmpty()) {
            data.put("results", List.of());
            data.put("message", "No policy that applies to this employee answers this. "
                    + PolicyAnswers.nothingFound(found));
            return Map.of("data", data);
        }
        List<Map<String, Object>> results = new ArrayList<>();
        for (Hit hit : shown) {
            String label = "R" + (handedOut.size() + 1);
            handedOut.put(label, hit);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", label);
            row.put("from", "%s v%s, section %s".formatted(hit.document(), hit.version(), hit.section()));
            row.put("text", hit.path() + "\n" + hit.text());
            results.add(row);
        }
        data.put("results", results);
        // Only values Horilla gave and that we know: a work record is free text.
        Map<String, Object> employee = new LinkedHashMap<>();
        if (found.reader().office() != null && PolicyText.OFFICES.contains(found.reader().office())) {
            employee.put("office", found.reader().office());
        }
        if (found.reader().contract() != null
                && List.of("Full-time", "Part-time", "Fixed-term").contains(found.reader().contract())) {
            employee.put("contract_type", found.reader().contract());
        }
        if (!employee.isEmpty()) {
            data.put("about_the_signed_in_employee", employee);
        }
        data.put("how_to_cite", MARKS_HELP);
        return Map.of("data", data);
    }

    /** The rules the text cites that this search really handed out, in order of first mention. A made-up label counts for nothing. */
    public List<Hit> cited(String text) {
        List<Hit> out = new ArrayList<>();
        Matcher m = MARK.matcher(text);
        while (m.find()) {
            for (String label : m.group(1).split("\\s*,\\s*")) {
                Hit hit = handedOut.get(label);
                if (hit != null && !out.contains(hit)) {
                    out.add(hit);
                }
            }
        }
        return out;
    }

    /** What the reader sees: no labels (the sources are shown apart), and no tool call that was written as text. */
    public static String clean(String text) {
        String without = MARK.matcher(TOOL_TAG.matcher(text).replaceAll("")).replaceAll("");
        return without.replaceAll("[ \\t]{2,}", " ").strip();
    }
}
