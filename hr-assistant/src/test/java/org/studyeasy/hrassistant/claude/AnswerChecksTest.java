package org.studyeasy.hrassistant.claude;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.studyeasy.hrassistant.assistant.IntentDetector;
import org.studyeasy.hrassistant.memory.Chat;
import org.studyeasy.hrassistant.memory.State;

/** An answer without any tool may ask, or repeat the employee's own words and figures. It may not state a figure or a rule. */
class AnswerChecksTest {

    static final IntentDetector INTENTS = new IntentDetector();
    static final String SAID = "I heard staff get 30 days, and 15 more";

    static boolean unfounded(String question, String reply, String said, boolean aboutRules) {
        boolean follows = INTENTS.isFollowUp(question) || INTENTS.isRecall(question);
        return AnswerChecks.unfounded(reply, question, said + "\n" + question, aboutRules, follows, INTENTS);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "is it true that staff get 30 days?|Yes, you get 30 days.",
            "and 30 days?|Yes, you are entitled to 30 days.",
            "what would a generous employer give?|25 days",
            "so do I have 15 left?|You have 15 left.",
            "so I have 15 days then|Yes, 15 days.",
            "I think staff are given 30 days|Right, 30 days.",
            "30 days it is|Yes, 30."})
    void figuresWithoutAToolAreNotShown(String question, String reply) {
        // Even a figure the employee said is not a fact: nothing here came from Horilla or a policy.
        assertThat(unfounded(question, reply, SAID, false)).as(reply).isTrue();
    }

    @Test
    void theEmployeesOwnDatesMayBeRepeated() {
        String said = "I can't take Friday 18 December off.";
        String question = "Which day did I say I can't take?";
        assertThat(unfounded(question, "Friday 18 December.", said, false)).isFalse();
        assertThat(unfounded(question, "Friday 25 December.", said, false)).isTrue();
    }

    @Test
    void aQuestionBackAboutTheEmployeesNumbersIsShown() {
        String question = "Should I take one, three or four days off?";
        String asks = "Do you want your balance after each? If so, I can check 1, 3 or 4 days.";
        assertThat(unfounded(question, asks, "", false)).isFalse();
        for (String told : List.of("Do you mean leave? You have 4 days.", "Do you mean leave? I can see 12 days.",
                "Yes, 3 days. Is that all?  Good.")) {
            assertThat(unfounded(question, told, "", false)).as(told).isTrue();
        }
    }

    @Test
    void aRuleNeedsItsSourceButOneShortQuestionDoesNot() {
        assertThat(unfounded("Who approves it?", "Your manager does.", "", true)).isTrue();
        assertThat(unfounded("Who approves it?", "Do you mean a leave request?", "", true)).isFalse();
        assertThat(unfounded("Who approves it?", "Do you mean a request? Managers do.", "", true)).isTrue();
    }

    @Test
    void aFollowUpAboutRulesContinuesTheRules() {
        Chat policy = chat("policy");
        assertThat(AnswerChecks.continuesRules("Who approves it?", policy, INTENTS)).isTrue();
        assertThat(AnswerChecks.continuesRules("Who approves it?", chat("claude_text"), INTENTS)).isTrue(); // how-to
        assertThat(AnswerChecks.continuesRules("and next week?", chat("claude_text"), INTENTS)).isFalse();
        assertThat(AnswerChecks.continuesRules("What about the second one?", policy, INTENTS)).isFalse();
        assertThat(AnswerChecks.continuesRules("Who approves it?", null, INTENTS)).isFalse();
        assertThat(AnswerChecks.continuesRules("Who approves it?", new Chat(1, State.EMPTY, "", List.of(), "policy"), INTENTS)).isFalse();
    }

    private static Chat chat(String lastIntent) {
        return new Chat(1, State.EMPTY, "", List.of(new UserMessage("q"), new AssistantMessage("a")), lastIntent);
    }
}
