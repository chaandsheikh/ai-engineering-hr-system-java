package org.studyeasy.hrassistant.claude;

import java.util.Set;
import java.util.regex.Pattern;
import org.studyeasy.hrassistant.assistant.IntentDetector;
import org.studyeasy.hrassistant.memory.Chat;
import org.studyeasy.hrassistant.memory.Figures;

/**
 * The checks on an answer Claude gave without any tool: it may ask a question or repeat the employee's own dates
 * and numbers, but it may not state a rule or a figure that nobody supplied.
 */
final class AnswerChecks {

    private static final int I = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    // Says what somebody has or may do, as opposed to repeating what they said.
    private static final Pattern CLAIM = Pattern.compile(
            "\\b(left|remain\\w*|balance|entitle\\w*|allow\\w*|polic\\w*|get|gets|have|approv\\w*)\\b", I);
    private static final Pattern TELLS = Pattern.compile(
            "\\byou(['\u2019]ll| will| do| can)? (have|get|take|carry)\\b|\\byou(['\u2019]re| are)\\b|\\byes\\b", I);
    private static final Pattern SENTENCE_END = Pattern.compile("[.!]\\s");
    private static final Pattern DIGIT = Pattern.compile("\\d");

    private AnswerChecks() {}

    /** True for an answer that must not be shown. {@code said} is everything the employee has said. */
    static boolean unfounded(String reply, String message, String said, boolean aboutRules, boolean follows,
                             IntentDetector intents) {
        boolean rules = aboutRules || (follows && intents.isHowTo(message));
        boolean asks = reply.stripTrailing().endsWith("?");
        if (rules && !(asks && !SENTENCE_END.matcher(reply).find())) {
            return true; // a rule needs its source; one short question does not
        }
        // "Which do you want to know? I can check 1, 3 or 4 days." is a question too.
        int mark = reply.indexOf('?');
        String question = mark < 0 ? reply : reply.substring(0, mark);
        String rest = mark < 0 ? "" : reply.substring(mark + 1);
        boolean opens = !SENTENCE_END.matcher(question).find() && !TELLS.matcher(rest).find();
        Set<String> figures = Figures.of(reply);
        if (asks || (mark >= 0 && opens)) {
            return !Figures.allSaid(figures, said);
        }
        if (follows ? figures.isEmpty() : !DIGIT.matcher(reply).find()) {
            return false;
        }
        return !(intents.isRecall(message) && Figures.allSaid(figures, said)) || CLAIM.matcher(reply).find();
    }

    /** "Who approves it?" after an answer from the policies is a policy question too. */
    static boolean continuesRules(String message, Chat chat, IntentDetector intents) {
        if (chat == null || chat.sent().isEmpty() || !intents.isFollowUp(message) || intents.pointsBack(message)) {
            return false;
        }
        return !intents.isRecall(message) && ("policy".equals(chat.lastIntent()) || intents.isHowTo(message));
    }
}
