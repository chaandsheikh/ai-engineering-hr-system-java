package org.studyeasy.hrassistant.memory;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Who said a number, a weekday or a month: a figure in an answer must come from a tool or from the employee. */
public final class Figures {

    private static final Map<String, String> NUMBERS = new HashMap<>();
    private static final Set<String> DATES = Set.of(
            "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "january", "february",
            "march", "april", "june", "july", "august", "september", "october", "november", "december");
    private static final Pattern WORD = Pattern.compile("\\d+(?:\\.\\d+)?|[A-Za-z]+");
    private static final Pattern ONE = Pattern.compile("\\bone\\b", Pattern.CASE_INSENSITIVE);

    static {
        List<String> words = List.of("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
                "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen",
                "nineteen", "twenty");
        for (int n = 0; n < words.size(); n++) {
            NUMBERS.put(words.get(n), String.valueOf(n));
        }
        NUMBERS.putAll(Map.of("thirty", "30", "forty", "40", "fifty", "50", "sixty", "60"));
    }

    private Figures() {}

    /** Every number, weekday and month in a text. "One" and "may" are too often just words. */
    public static Set<String> of(String text) {
        Set<String> found = new HashSet<>();
        Matcher m = WORD.matcher(text);
        while (m.find()) {
            String word = m.group();
            String low = word.toLowerCase(Locale.ROOT);
            if (Character.isDigit(word.charAt(0))) {
                found.add(new BigDecimal(word).stripTrailingZeros().toPlainString());
            } else if (NUMBERS.containsKey(low) && !low.equals("one")) {
                found.add(NUMBERS.get(low));
            } else if (DATES.contains(low)) {
                found.add(low);
            }
        }
        return found;
    }

    /** True when every figure in {@code found} appears in the words {@code said}. */
    public static boolean allSaid(Set<String> found, String said) {
        Set<String> known = new HashSet<>(of(said));
        if (ONE.matcher(said).find()) {
            known.add("1");
        }
        return known.containsAll(found);
    }

    /** The employee's own words, as far as the chat is remembered: the question now, the earlier ones, the notes. */
    public static String saidByEmployee(Chat chat, String question) {
        if (chat == null) {
            return question;
        }
        List<String> said = new java.util.ArrayList<>(List.of(question));
        said.addAll(chat.earlierQuestions());
        said.addAll(chat.state().facts());
        said.addAll(chat.state().options());
        return String.join("\n", said);
    }
}
