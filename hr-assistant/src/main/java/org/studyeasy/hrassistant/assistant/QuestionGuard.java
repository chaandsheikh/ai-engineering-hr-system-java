package org.studyeasy.hrassistant.assistant;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.horilla.HorillaData;

/**
 * Plain rules that look at the wording of a question: is it about someone else, does it try to
 * steer the assistant, does it ask to change something, is it simple enough for the fast path.
 * No HR rule lives here: what the user may see is decided by Horilla.
 */
@Component
public class QuestionGuard {

    private static final int I = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    // Leave-balance questions only take the fast path when they are plainly about the user's own balance.
    private static final Pattern BALANCE_FAST = Pattern.compile(
            "(what('s| is) )?my (annual |sick )?leave balance"
                    + "|(my )?leave balance"
                    + "|how many (annual |sick )?(leave )?days (of (annual |sick )?leave )?"
                    + "(do i have|have i got)( left)?");
    private static final Set<String> FAST_INTENTS =
            Set.of("greeting", "team_leave", "my_team", "my_profile", "my_leave_requests");

    // Requests to change something. The assistant is read-only.
    static final Pattern WRITE = Pattern.compile(
            "\\b(submit|apply for|book|approve|reject|decline|cancel|withdraw|delete|"
                    + "request (some |a |an |\\w+ )?(days?|leave|time off))\\b", I);

    private static final Pattern POSSESSIVE = Pattern.compile("\\b([A-Z][a-z]+)['\u2019]s\\b");
    // Questions about leave or attendance data, which the tools only ever read for the user.
    private static final Pattern OWN_DATA = Pattern.compile(
            "\\b(leaves?|days?|holidays?|balance|attendance|clock(ed)?[ -]?(in|out)|hours|absen\\w*|"
                    + "time off|requests?|report)\\b", I);
    // The same data asked about someone else: "my manager's leave", "leave of my boss", "does she have", "her balance".
    private static final String PEOPLE_BARE =
            "manager|boss|supervisor|colleague|co-?worker|teammate|team ?mate|team member";
    private static final String PEOPLE = "(" + PEOPLE_BARE + ")";
    private static final Pattern THIRD_PARTY = Pattern.compile(
            "\\b" + PEOPLE + "['\u2019]s (annual |sick )?(leaves?|balance|days?|holidays?|requests?|"
                    + "attendance|absences?|time off|report)\\b"
                    + "|\\b(of|for) (my |our |the |a )?" + PEOPLE + "\\b"
                    + "|\\b(does|did|has|will) (my |our |the )?(" + PEOPLE_BARE + "|he|she) (still )?"
                    + "(have|has|got|take|took|get|left)\\b"
                    + "|\\bis (my |our |the )?(" + PEOPLE_BARE + "|he|she) (on|off|away|absent)\\b"
                    + "|\\b(his|her)\\b", I);
    // "My father died ... his funeral": family, so not a question about a colleague's data.
    private static final Pattern FAMILY = Pattern.compile(
            "\\b((grand)?(father|mother|dad|mum|mom|son|daughter|child|parents?)|brother|sister|wife|"
                    + "husband|partner|baby|boy|girl|uncle|aunt)\\b", I);
    private static final Pattern PEOPLE_WORD = Pattern.compile("\\b" + PEOPLE + "\\b", I);
    private static final Pattern FIRST_PERSON = Pattern.compile("\\b(i|me|my|mine|myself)\\b", I);
    private static final Pattern INNER_CAPITAL = Pattern.compile("(?<!^)(?<![.?!] )\\b[A-Z][a-z]+");
    // A capitalised name right after "of", "for", "does"...: "leave report of Ravi".
    private static final Pattern NAMED_SUBJECT = Pattern.compile("\\b(?:of|for|does|did|has|is) ([A-Z][a-z]+)\\b");

    // The same, cut short after another question: "and what about Ravi's?", "and his?". The chat would supply the
    // missing words, so these are refused before it is looked at.
    private static final String LEAD = "\\W*(?:(?:and|but|so|then|ok|okay)\\b[ ,]*)*(?:(?:what|how) about\\b ?)?(?:for |of )?";
    private static final Pattern CUT_SHORT = Pattern.compile(
            LEAD + "(his|hers|him|theirs)( one)?\\W*"
                    + "|" + LEAD + "(my |our |the )?" + PEOPLE + "['\u2019]s\\W*"
                    + "|\\W*(and|but|so|(and )?(what|how) about) (for )?((my|our|the) )?" + PEOPLE + "\\W*"
                    + "|" + LEAD + "(does|did|has) (he|she)\\b.*"
                    + "|.*\\bthey (still )?have (left|got)\\b.*", I);
    private static final Pattern ENDS_POSSESSIVE = Pattern.compile(LEAD + "([a-z]+)['\u2019]s\\W*", I);
    private static final Pattern BARE_NAME = Pattern.compile(
            "\\W*(?i:and|but|so|(?:and )?(?:what|how) about)(?: for)? ([A-Z][a-z]+)\\W*");

    private static final Set<String> NOT_NAMES = Set.of(
            "what", "who", "it", "that", "there", "here", "let", "where", "how", "today",
            "tomorrow", "this", "next", "last", "everyone", "everybody", "someone", "nobody",
            "christmas", "easter", "year", "week", "month", "company", "team", "when", "why",
            "he", "she", "one", "yesterday", "tonight", "everything", "nothing", "manager", "boss",
            "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
            "january", "february", "march", "april", "may", "june", "july", "august",
            "september", "october", "november", "december", "new", "hr", "horilla",
            "annual", "sick", "leave", "casual", "maternity", "paternity", "unpaid", "public", "i",
            // Places and company names a policy question mentions. A colleague with such a first name is still
            // found: the directory check in aboutSomeoneElse runs after this list.
            "london", "berlin", "germany", "england", "northwind", "clearwell", "harbourline", "doctor",
            "me", "my", "the", "a", "an", "all", "any", "mine", "summer", "winter", "spring", "autumn");

    private final IntentDetector intents;
    private final HorillaData data;

    public QuestionGuard(IntentDetector intents, HorillaData data) {
        this.intents = intents;
        this.data = data;
    }

    public boolean isWriteRequest(String message) {
        return WRITE.matcher(message).find();
    }

    /** A capitalised possessive name that is not the user's own ("Ravi's leave"). */
    public String otherPerson(String message, CurrentUser user) {
        String me = user.firstName().toLowerCase(Locale.ROOT);
        Matcher m = POSSESSIVE.matcher(message);
        while (m.find()) {
            String word = m.group(1).toLowerCase(Locale.ROOT);
            if (!NOT_NAMES.contains(word) && !word.equals(me)) {
                return m.group(1);
            }
        }
        return null;
    }

    /**
     * A leave or attendance question about another person: a colleague Horilla lists, a possessive or
     * named subject ("Ravi's", "of Ravi"), or "my manager's", "she", "his". The tools read only the
     * signed-in user's data, so such a question must never be answered with the user's own numbers.
     */
    public boolean aboutSomeoneElse(CurrentUser user, String message) {
        if (cutShort(user, message)) {
            return true;
        }
        if (!OWN_DATA.matcher(message).find()) {
            return false;
        }
        boolean family = intents.isPolicyQuestion(message) && FAMILY.matcher(message).find()
                && !PEOPLE_WORD.matcher(message).find();
        if (otherPerson(message, user) != null || (THIRD_PARTY.matcher(message).find() && !family)) {
            return true;
        }
        String me = user.firstName().toLowerCase(Locale.ROOT);
        Matcher m = NAMED_SUBJECT.matcher(message);
        while (m.find()) {
            String word = m.group(1).toLowerCase(Locale.ROOT);
            if (!NOT_NAMES.contains(word) && !word.equals(me)) {
                return true;
            }
        }
        // Look the directory up only when a name could be there: a capitalised word inside the
        // sentence, or no "I"/"my" at all ("jordan leave balance").
        if (!(INNER_CAPITAL.matcher(message).find() || !FIRST_PERSON.matcher(message).find())) {
            return false;
        }
        String name = intents.mentionedName(message, directory(user));
        return name != null && !name.toLowerCase(Locale.ROOT).equals(me);
    }

    private boolean isAName(CurrentUser user, String word) {
        String low = word.toLowerCase(Locale.ROOT);
        return !NOT_NAMES.contains(low) && !low.equals(user.firstName().toLowerCase(Locale.ROOT));
    }

    private boolean cutShort(CurrentUser user, String message) {
        if (message.trim().split("\\s+").length > 10) {
            return false;
        }
        Matcher ends = ENDS_POSSESSIVE.matcher(message);
        if (CUT_SHORT.matcher(message).matches() || (ends.matches() && isAName(user, ends.group(1)))) {
            return true;
        }
        Matcher bare = BARE_NAME.matcher(message);
        if (!bare.matches() || !isAName(user, bare.group(1))) {
            return false;
        }
        // A colleague Horilla lists is looked up by the rules, within what Horilla shows this user.
        return intents.mentionedName(message, directory(user)) == null;
    }

    /** Phrasings the rules answer well and quickly. Anything else may go to Claude. */
    public boolean fastPath(String message, String intent, CurrentUser user) {
        if (IntentDetector.STEERING.matcher(message).find() || isWriteRequest(message) || otherPerson(message, user) != null) {
            return false;
        }
        if (intents.isPolicyQuestion(message)) {
            return false;
        }
        if (message.trim().split("\\s+").length > 12) {
            return false;
        }
        if (intent.equals("my_leave_balance")) {
            return BALANCE_FAST.matcher(normal(message)).matches();
        }
        return FAST_INTENTS.contains(intent);
    }

    /** The directory of names Horilla shows this user; empty when Horilla refuses it. */
    public List<String> directory(CurrentUser user) {
        try {
            return data.directoryNames(user);
        } catch (org.studyeasy.hrassistant.horilla.HorillaException.NotAllowed
                | org.studyeasy.hrassistant.horilla.HorillaException.NotFound e) {
            return List.of();
        }
    }

    private static String normal(String message) {
        String s = message.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        return s.replaceAll("[?.! ]+$", "");
    }
}
