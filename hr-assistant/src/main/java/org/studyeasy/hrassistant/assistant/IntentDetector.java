package org.studyeasy.hrassistant.assistant;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Phase 1: simple rules decide what was asked. No LLM, so no prompt can widen access:
 * an intent maps to exactly one allowlisted Horilla read, and unknown requests get help text.
 */
@Component
public class IntentDetector {

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    static final Pattern REFUSED_TOPICS =
            Pattern.compile("\\b(salar\\w*|pay ?slips?|payroll|wages?|pay|bonus\\w*|bank)\\b", FLAGS);

    // The order matters: the first rule that matches wins.
    private static final Map<String, Pattern> RULES = new LinkedHashMap<>();

    static {
        RULES.put("team_leave", Pattern.compile(
                "\\b(team|who('s| is)?|everyone|staff|employees)\\b.*\\b(leave|off|holiday)", FLAGS));
        RULES.put("my_leave_requests", Pattern.compile("\\b(my )?(leave )?(requests?|applications?|history)\\b", FLAGS));
        RULES.put("my_leave_balance",
                Pattern.compile("\\b(leave|days? off|annual|sick|balance|holidays? left)\\b", FLAGS));
        RULES.put("my_team",
                Pattern.compile("\\b(my team|team members|who reports|reports to me|direct reports)\\b", FLAGS));
        RULES.put("my_profile", Pattern.compile(
                "\\b(my (job|title|role|department|manager|profile|location)|who am i|joining date|when did i join)\\b",
                FLAGS));
        RULES.put("greeting", Pattern.compile("^\\s*(hi|hello|hey|good (morning|afternoon|evening))\\b", FLAGS));
    }

    public String detect(String message) {
        if (REFUSED_TOPICS.matcher(message).find()) {
            return "refused_topic";
        }
        for (Map.Entry<String, Pattern> rule : RULES.entrySet()) {
            if (rule.getValue().matcher(message).find()) {
                return rule.getKey();
            }
        }
        return "unknown";
    }

    /** A colleague's first or full name that appears in the message, if any. */
    public String mentionedName(String message, List<String> names) {
        java.util.Set<String> words = new java.util.HashSet<>();
        Matcher m = Pattern.compile("[A-Za-z']+").matcher(message);
        while (m.find()) {
            words.add(m.group().toLowerCase(Locale.ROOT));
        }
        String lowerMessage = message.toLowerCase(Locale.ROOT);
        for (String full : names) {
            String[] parts = full.trim().split("\\s+");
            if (parts.length > 0 && !parts[0].isEmpty()
                    && (words.contains(parts[0].toLowerCase(Locale.ROOT))
                            || lowerMessage.contains(full.toLowerCase(Locale.ROOT)))) {
                return parts[0];
            }
        }
        return null;
    }
}
