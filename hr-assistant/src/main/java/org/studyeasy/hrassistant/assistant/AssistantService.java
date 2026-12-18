package org.studyeasy.hrassistant.assistant;

import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.claude.ClaudeAssistant;
import org.studyeasy.hrassistant.claude.ClaudeAssistant.ClaudeFailure;
import org.studyeasy.hrassistant.memory.Chat;

/**
 * Answers one question, typed or spoken, as the verified user.
 *
 * <ul>
 *   <li>rules: pay questions, simple phrasings, colleague names, and every question when Claude is off.</li>
 *   <li>claude: Claude picks approved read-only tools and words the answer from their results.</li>
 *   <li>rules_fallback: Claude was unavailable, refused, or hit its round or time limit.</li>
 * </ul>
 */
@Service
public class AssistantService {

    private static final Logger log = LoggerFactory.getLogger(AssistantService.class);

    private final IntentDetector intents;
    private final QuestionGuard guard;
    private final RulesAnswerer rules;
    private final ClaudeAssistant claude;

    public AssistantService(IntentDetector intents, QuestionGuard guard, RulesAnswerer rules, ClaudeAssistant claude) {
        this.intents = intents;
        this.guard = guard;
        this.rules = rules;
        this.claude = claude;
    }

    public Answer answer(CurrentUser user, String message) {
        return answer(user, message, null);
    }

    /**
     * Every check before Claude looks at the message alone, never at the chat's text: nothing said earlier can talk
     * the assistant into an answer it would refuse now.
     */
    public Answer answer(CurrentUser user, String message, Chat chat) {
        String intent = intents.detect(message);
        if (chat != null && "team_leave".equals(chat.lastIntent()) && intents.isAnotherTime(message)) {
            // "And next week?" about the team: asked of Horilla again, with the rights of now.
            return rules.answer(user, "Who is on leave, " + message);
        }
        if (intent.equals("refused_topic") || !claude.enabled() || guard.fastPath(message, intent, user)) {
            return rules.answer(user, message);
        }
        // Questions about someone else are refused here, before Claude: no model, no tool call.
        boolean policy = intents.isPolicyQuestion(message);
        if ((policy || (!intent.equals("team_leave") && !intent.equals("my_team")))
                && guard.aboutSomeoneElse(user, message)) {
            return rules.answer(user, message);
        }
        String name = intents.mentionedName(message, guard.directory(user));
        if (name != null && !name.toLowerCase(Locale.ROOT).equals(user.firstName().toLowerCase(Locale.ROOT))) {
            return rules.answer(user, message);
        }
        try {
            return claude.answer(user, message, chat);
        } catch (ClaudeFailure e) {
            log.warn("claude fallback to rules reason={}", e.getMessage());
            return rules.answer(user, message).withRoute("rules_fallback");
        }
    }
}
