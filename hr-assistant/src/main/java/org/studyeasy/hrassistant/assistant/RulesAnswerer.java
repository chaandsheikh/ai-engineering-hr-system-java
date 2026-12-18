package org.studyeasy.hrassistant.assistant;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.horilla.HorillaData;
import org.studyeasy.hrassistant.horilla.HorillaData.Person;
import org.studyeasy.hrassistant.horilla.HorillaException;

/** Phase 1: one intent, one allowlisted Horilla read, one fixed template. No LLM. */
@Component
public class RulesAnswerer {

    // What each intent reads. It is reported as tools_used on the rules route too.
    static final Map<String, List<String>> INTENT_TOOLS = Map.of(
            "my_leave_balance", List.of("get_my_leave_balance"),
            "my_leave_requests", List.of("get_my_leave_requests"),
            "my_profile", List.of("get_my_profile"),
            "team_leave", List.of("get_team_leave_requests"),
            "my_team", List.of("get_visible_people"),
            "colleague", List.of("find_colleague"));

    private final IntentDetector intents;
    private final QuestionGuard guard;
    private final HorillaData data;
    private final PolicyAnswers policyAnswers;

    public RulesAnswerer(IntentDetector intents, QuestionGuard guard, HorillaData data, PolicyAnswers policyAnswers) {
        this.intents = intents;
        this.guard = guard;
        this.data = data;
        this.policyAnswers = policyAnswers;
    }

    public Answer answer(CurrentUser user, String message) {
        String intent = intents.detect(message);
        boolean policy = intents.isPolicyQuestion(message);
        // The rules see one message at a time: a follow-up that lost its subject is not guessed at.
        boolean cannotFollow = intents.isRecall(message)
                || (intent.equals("unknown") && intents.isFollowUp(message))
                || (intent.equals("my_leave_balance") && intents.pointsBack(message));
        boolean lost = cannotFollow && !intents.namesARule(message);
        try {
            if (intent.equals("refused_topic")) {
                return Answer.rules(Replies.REFUSED, intent);
            }
            if (guard.isWriteRequest(message) && !(policy && intents.isHowTo(message))) {
                return Answer.rules(Replies.READ_ONLY, "write_refused");
            }
            if (intent.equals("greeting")) {
                return Answer.rules(Replies.greeting(user.firstName()), intent);
            }
            if ((policy || (!intent.equals("team_leave") && !intent.equals("my_team")))
                    && guard.aboutSomeoneElse(user, message)) {
                // Never answer someone else's leave question with the user's own numbers.
                return Answer.rules(Replies.OWN_ONLY, "other_person");
            }
            if (policy && !lost) {
                return policyAnswers.answer(user, message);
            }
            String possessive = guard.otherPerson(message, user);
            if (intent.equals("unknown") || intent.equals("my_profile") || possessive != null) {
                String name = intents.mentionedName(message, guard.directory(user));
                if (name != null && !name.toLowerCase(Locale.ROOT).equals(user.firstName().toLowerCase(Locale.ROOT))) {
                    Person person = data.findColleague(user, name);
                    List<String> tools = INTENT_TOOLS.get("colleague");
                    if (person == null) {
                        return Answer.rules(Replies.NOT_ALLOWED, "colleague", tools);
                    }
                    return Answer.rules(Replies.colleague(person), "colleague", tools);
                }
                if (possessive != null) {
                    // Someone Horilla does not show this user at all: nothing to look up.
                    return Answer.rules(Replies.NOT_ALLOWED, "other_person");
                }
            }
            if (lost) {
                return Answer.rules(Replies.ASK_IN_FULL, "unclear");
            }
            List<String> tools = INTENT_TOOLS.getOrDefault(intent, List.of());
            return switch (intent) {
                case "my_profile" -> Answer.rules(Replies.profile(data.myProfile(user)), intent, tools);
                case "my_leave_balance" -> Answer.rules(Replies.balances(data.leaveBalances(user)), intent, tools);
                case "my_leave_requests" -> Answer.rules(Replies.myRequests(data.myLeaveRequests(user)), intent, tools);
                case "team_leave" -> Answer.rules(Replies.teamRequests(data.teamLeaveRequests(user)), intent, tools);
                case "my_team" -> Answer.rules(Replies.team(data.visiblePeople(user), user.employeeId()), intent, tools);
                default -> unknown(user, message, intent);
            };
        } catch (HorillaException.NotAllowed | HorillaException.NotFound e) {
            return Answer.rules(Replies.NOT_ALLOWED, intent, INTENT_TOOLS.getOrDefault(intent, List.of()));
        }
    }

    /** Not a question the rules know: the policies may still answer it, otherwise help text. */
    private Answer unknown(CurrentUser user, String message, String intent) {
        if (intent.equals("unknown")) {
            Answer found = policyAnswers.answer(user, message);
            if (!found.sources().isEmpty()) {
                return found;
            }
        }
        return Answer.rules(Replies.HELP, intent);
    }
}
