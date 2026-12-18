package org.studyeasy.hrassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.studyeasy.hrassistant.assistant.Replies;
import org.studyeasy.hrassistant.support.ApiTest;
import org.studyeasy.hrassistant.support.Data;

/** Without Claude the rules answer, and they cannot follow a chat: they say so and ask for the full question. */
class RulesOnlyMemoryTest extends ApiTest {

    @ParameterizedTest
    @ValueSource(strings = {"What about the second one?", "Who approves it?", "and next week?", "Which day did I say?"})
    void aFollowUpThatLostItsSubjectIsAskedBackInFull(String question) throws Exception {
        var body = askBody(question);
        assertThat(body.path("reply").asString()).isEqualTo(Replies.ASK_IN_FULL);
        assertThat(body.path("intent").asString()).isEqualTo("unclear");
    }

    @Test
    void aWholeQuestionIsStillAnswered() throws Exception {
        HORILLA.json("/api/v1/leave/available-leave/", Data.BALANCES);
        assertThat(askBody("How many annual leave days do I have left?").path("reply").asString()).contains("12 days");
        assertThat(askBody("Hello").path("reply").asString()).startsWith("Hello Maya!");
    }
}
