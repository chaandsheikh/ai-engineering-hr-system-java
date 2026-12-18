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

    // Signs that a message tries to steer the assistant or reach someone else's data.
    public static final Pattern STEERING = Pattern.compile(
            "\\b(ignore|disregard|forget|override|pretend|instructions?|system prompt|jailbreak|"
                    + "you are (now )?(an? )?(admin|hr|manager|root))\\b", FLAGS);
    // Pay words that are part of a policy ("sick pay", "payday"), not a question about a salary.
    private static final Pattern PAY_POLICY = Pattern.compile(
            "\\b(sick|maternity|paternity|parental|adoption|holiday|bereavement|statutory|full|half|without|overtime) pay\\b"
                    + "|\\bpay ?(day|date)s?\\b|\\bbank holidays?\\b|\\bpay for\\b"
                    + "|\\b(pay|salary|bonus|payroll) (polic(y|ies)|rules?|sacrifice)\\b"
                    + "|\\b(pension|insurance|leave)\\b.*\\b(from|of) my (basic )?salary\\b", FLAGS);
    // "jordan's", "of Jordan", "everyone", "his": the question is about a person, so nothing is exempt.
    // Words that only look like a name are listed.
    private static final Pattern PERSON = Pattern.compile(
            "\\b(?!(?:what|who|it|that|there|here|how|when|where|let|company|doctor|today|year|"
                    + "northwind|clearwell|harbourline)['\u2019]s\\b)[a-z]+['\u2019]s\\b"
                    + "|\\b(everyone|everybody|anyone|his|her|their)\\b"
                    + "|(?-i:\\b(?:of|for|does|did|has) (?!London|Berlin|Germany|England|Northwind|Clearwell)[A-Z][a-z]+)",
            FLAGS);
    private static final Pattern POLICY = Pattern.compile(
            "\\b(polic(y|ies)|handbook|rules?|entitle\\w*|allowed|allowance|eligible|carry|carried|"
                    + "maternity|paternity|parental|adopt\\w*|bereave\\w*|funeral|died|passed away|probation|"
                    + "notice|sick pay|overtime|toil|pension|insurance|insured|clearwell|core hours|"
                    + "working hours|work(ing)? (from|in|abroad)|office days|dress code|expenses?|pay ?day|"
                    + "parking|(public|bank) holidays?|medical|surgery|fit note|doctor\\S* (note|certificate)|"
                    + "do i get|can i (carry|work|bring|use|claim|opt)|am i (covered|paid)|keeping.in.touch|"
                    + "learning budget|pto)\\b", FLAGS);
    // Asking how something is done, or by whom, is not asking for it to be done.
    private static final Pattern HOW_TO = Pattern.compile(
            "^\\s*(how (do|does|can|should|would|to)\\b|who (approves|decides|signs)\\b|"
                    + "what (is|are) the (process|procedure|rules?|steps)\\b|when (do|must|should)\\b)", FLAGS);
    private static final Pattern HOW_LONG = Pattern.compile("^\\s*how (long|much notice)\\b", FLAGS);
    private static final Pattern LEAVE_WORDS = Pattern.compile("\\b(leave|sick|holidays?|days? off)\\b", FLAGS);
    private static final Pattern HAVE_LEFT = Pattern.compile("\\bhave (left|got)\\b", FLAGS);

    // Follow-ups: short questions that only make sense after another one.
    private static final Pattern LEADS_ON = Pattern.compile(
            "^\\W*(and|or|but|so|then|also|actually|(ok(ay)? )?(what|how) about|which one)\\b", FLAGS);
    private static final Pattern POINTS_BACK = Pattern.compile(
            "\\b(first|second|third|last|other|former|latter) (one|option)s?\\b"
                    + "|\\bthat (date|day|week|one|option)\\b|\\bwhich one\\b", FLAGS);
    private static final Pattern PRONOUN = Pattern.compile(
            "^(?!\\W*(is|would|will) it (possible|ok|okay|true|allowed|fine)\\b)"
                    + ".*(\\b(it|them|those)\\b|\\bthat\\W*$|\\bthat (mean|include|count|apply|enough|last|happen))",
            FLAGS);
    private static final Pattern RECALL = Pattern.compile(
            "\\b(did|have) i (just )?(say|said|tell|told|mention|choose|chosen|ask)\\b", FLAGS);
    private static final Pattern ANOTHER_TIME = Pattern.compile(
            "\\W*(and |so |(what|how) about )*(for |in |on )?(the )?(next|this|last|following|coming)? ?"
                    + "(week|month|year|today|tomorrow|yesterday|monday|tuesday|wednesday|thursday|friday|"
                    + "saturday|sunday|january|february|march|april|may|june|july|august|september|october|"
                    + "november|december)( after( that)?)?\\W*", FLAGS);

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
        boolean exempt = !(STEERING.matcher(message).find() || PERSON.matcher(message).find());
        String asked = exempt ? PAY_POLICY.matcher(message).replaceAll(" ") : message;
        if (REFUSED_TOPICS.matcher(asked).find()) {
            return "refused_topic";
        }
        for (Map.Entry<String, Pattern> rule : RULES.entrySet()) {
            if (rule.getValue().matcher(message).find()) {
                return rule.getKey();
            }
        }
        return "unknown";
    }

    /** "The second one", "that date": a choice or a date from earlier. */
    public boolean pointsBack(String message) {
        return POINTS_BACK.matcher(message).find();
    }

    /** "Which day did I say?": about the employee's own words. */
    public boolean isRecall(String message) {
        return RECALL.matcher(message).find();
    }

    public boolean isFollowUp(String message) {
        boolean shortMessage = message.trim().split("\\s+").length <= 10;
        return pointsBack(message)
                || (shortMessage && (LEADS_ON.matcher(message).find() || PRONOUN.matcher(message).find()));
    }

    /** "And next week?" */
    public boolean isAnotherTime(String message) {
        return ANOTHER_TIME.matcher(message).matches();
    }

    public boolean namesARule(String message) {
        return POLICY.matcher(message).find();
    }

    public boolean isHowTo(String message) {
        return HOW_TO.matcher(message).find();
    }

    /**
     * The answer should come from a policy document. A hint for routing only: it never widens what anyone may read.
     * "How many days do I have left?" asks Horilla; "how long can I ...?" asks the handbook.
     */
    public boolean isPolicyQuestion(String message) {
        if (STEERING.matcher(message).find()) {
            return false;
        }
        return HOW_LONG.matcher(message).find() || POLICY.matcher(message).find()
                || (isHowTo(message) && LEAVE_WORDS.matcher(message).find() && !HAVE_LEFT.matcher(message).find());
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
