package org.studyeasy.hrassistant.actions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * What our code decides about an action, alone: whether a message asks for one, whether a short answer is a yes,
 * whether the dates can be right, how many working days they are, and the hash that binds a yes to the exact
 * details. No Claude, no Horilla, no database here.
 */
public final class ActionRules {

    private ActionRules() {}

    /** Leave can be asked for up to this far ahead, and this many working days at once. */
    public static final int MAX_DAYS_AHEAD = 366;
    public static final int MAX_WORKING_DAYS = 30;
    public static final int REASON_LENGTH = 200;

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;

    private static Pattern re(String regex) {
        return Pattern.compile(regex, FLAGS);
    }

    // A request to act, said as a request: "I need ... off", "book me ...", "cancel my request".
    // Questions ("Should I take...?", "If I take...", "How do I request...?") are never actions.
    private static final String VERB = "(book|submit|request|put in|apply for|take)";
    private static final Pattern IMPERATIVE = re("^\\W*(please\\s+)?((can|could|would) you\\s+)?(please\\s+)?" + VERB + "\\b");
    private static final Pattern WISH = re("^\\W*i(?:'d| would)? (?:like|need|want)\\b.*\\b(off|leave|holiday|vacation)\\b");
    private static final Pattern CANCEL = re(
            "^\\W*(please\\s+)?((can|could|would) you\\s+)?(please\\s+)?(cancel|withdraw)\\s+(my|the)\\b");
    private static final Pattern QUESTION = re("\\?|^\\W*(if|should|how|what|when|where|why|who|which|is|are|do|does|did|"
            + "will|would|can i|could i|may i)\\b|\\b(have decided|decided to|planning|thinking)\\b");
    private static final Pattern POLITE_QUESTION = re("^\\W*(can|could|would) you\\b");
    // A read is never an action, however politely it is asked: "Please show my leave balance".
    private static final Pattern READ = re("\\b(show|tell|know|see|check|list|explain|view|look|find|status|balance|left|"
            + "remaining|how many|how much|polic(y|ies)|about|history|report|details?)\\b");
    // Manager words never start anything: only a card and a yes decide.
    private static final Pattern MANAGER = re("\\b(approve|reject|decline)\\w*\\b");

    // Only clear words: a bare "ok", "sure" or "yeah" said to something else must not send a request.
    private static final String YES = "(yes|confirm(ed)?|go ahead|send it|do it)";
    private static final Map<String, Pattern> ANSWERS = Map.of(
            "approve", re("\\W*(" + YES + "\\W+)?approve( it| this| the request)?( please)?\\W*"),
            "reject", re("\\W*(no\\W+)?(reject|decline)( it| this| the request)?( please)?\\W*"),
            "yes", re("\\W*((ok(ay)?|sure)\\W+)?" + YES + "(\\W+(please|send it|go ahead|do it))?\\W*"),
            "no", re("\\W*(no|nope|cancel|don'?t|do not|stop)(\\W+(thanks|thank you|cancel it))?\\W*"));
    private static final String[] ANSWER_ORDER = {"approve", "reject", "yes", "no"};

    /** "request" or "cancel" when the message asks to act; null for everything else, which keeps the question path. */
    public static String wantsAction(String message) {
        if (MANAGER.matcher(message).find() || READ.matcher(message).find()) {
            return null;
        }
        boolean polite = IMPERATIVE.matcher(message).find() || CANCEL.matcher(message).find();
        if (QUESTION.matcher(message).find() && !(polite && message.strip().endsWith("?")
                && POLITE_QUESTION.matcher(message).find())) {
            return null;
        }
        if (CANCEL.matcher(message).find()) {
            return "cancel";
        }
        return IMPERATIVE.matcher(message).find() || WISH.matcher(message).find() ? "request" : null;
    }

    /** "yes", "no", "approve" or "reject" when the whole message is only that answer. */
    public static String answerWord(String message) {
        for (String word : ANSWER_ORDER) {
            if (ANSWERS.get(word).matcher(message.strip()).matches()) {
                return word;
            }
        }
        return null;
    }

    /**
     * Monday to Friday. Public holidays are not visible to employees in Horilla's API (403), so Horilla's own
     * count is compared after sending (docs/ACTIONS.md).
     */
    public static int workingDays(LocalDate start, LocalDate end) {
        int days = 0;
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days++;
            }
        }
        return days;
    }

    /** Why these dates cannot be asked for, or null. */
    public static String dateProblem(LocalDate start, LocalDate end, LocalDate today) {
        if (!start.isAfter(today)) {
            return "not_future";
        }
        if (end.isBefore(start)) {
            return "end_before_start";
        }
        if (ChronoUnit.DAYS.between(today, end) > MAX_DAYS_AHEAD) {
            return "too_far";
        }
        int days = workingDays(start, end);
        if (days == 0) {
            return "no_working_days";
        }
        return days > MAX_WORKING_DAYS ? "too_long" : null;
    }

    private static final JsonMapper CANONICAL = JsonMapper.builder().build();

    /**
     * The yes is bound to this: who acts, what kind, and exactly the details to be sent. Keys are sorted at every
     * level and the text is hashed, so the order of the details and how a number was read back from JSON
     * (an int or a long) cannot change it.
     */
    public static String argsHash(String kind, int actor, Map<String, Object> args) {
        Map<String, Object> all = new TreeMap<>();
        all.put("kind", kind);
        all.put("actor", actor);
        all.put("args", sorted(args));
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(CANONICAL.writeValueAsString(all).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object sorted(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new TreeMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), sorted(v)));
            return out;
        }
        if (value instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
            return n.longValue(); // 2, 2L and 2.0 are the same number
        }
        return value;
    }

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM uuuu", Locale.ENGLISH);

    public static String dayText(LocalDate d) {
        return DAY.format(d);
    }

    public static String datesText(LocalDate start, LocalDate end) {
        return start.equals(end) ? dayText(start) : dayText(start) + " to " + dayText(end);
    }

    /** 2 for 2.0, 1.5 for 1.5. */
    public static String daysText(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }
}
