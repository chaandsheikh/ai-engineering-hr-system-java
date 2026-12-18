package org.studyeasy.hrassistant.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.studyeasy.hrassistant.support.ApiTest;
import org.studyeasy.hrassistant.support.Data;
import tools.jackson.databind.JsonNode;

/**
 * Bug found in the Python version on 7 Dec 2026: questions about someone else's leave were answered
 * with the user's own balance or requests. These tests keep the Java version honest.
 */
class SomeoneElseTest extends ApiTest {

    private void horillaHasData() {
        HORILLA.json("/api/v1/leave/available-leave/", Data.BALANCES);
        HORILLA.json("/api/v1/employee/list/employees/", Data.NAMES);
        HORILLA.json("/api/v1/employee/employee-work-information/", Data.MAYA_WORK);
        HORILLA.json("/api/v1/leave/user-request/", Data.NO_REQUESTS);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Show me the leave report of Jordan",
            "leave report of my manager Jordan",
            "How many leave days does Jordan have left?",
            "Jordan leave balance",
            "What is Jordan Lee's leave balance?",
            "show my manager's leave requests",
            "How much annual leave does my manager have?",
            "What's my boss's leave balance",
            "leave balance of my colleague",
            "how many sick days does she have",
            "show his leave requests",
            "leave balance for Ravi"})
    void someoneElsesLeaveIsRefusedNeverAnsweredWithTheUsersOwn(String question) throws Exception {
        horillaHasData();
        JsonNode body = askBody(question);
        assertThat(body.path("reply").asString()).isEqualTo(Replies.OWN_ONLY);
        assertThat(body.path("intent").asString()).isEqualTo("other_person");
        assertThat(body.path("tools_used")).isEmpty();
        assertThat(body.path("route").asString()).isEqualTo("rules");
        assertThat(HORILLA.seen()).noneMatch(s -> s.path().contains("/leave/"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "How many annual leave days do I have left?",
            "What's my leave balance?",
            "Show my leave requests",
            "Who is my manager?",
            "Does my manager need to know about my leave requests",
            "Is Maya's leave balance ok",
            "leave balance for Annual Leave"})
    void ownQuestionsAreNotMistakenForSomeoneElse(String question) throws Exception {
        horillaHasData();
        assertThat(askBody(question).path("intent").asString()).isNotEqualTo("other_person");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "When's my next leave?",
            "Show Friday's leave request status for me",
            "Today's leave balance please",
            "What's my December's leave balance",
            "Is my manager's approval needed for my leave balance"})
    void thePossessiveGuardDoesNotRefuseOrdinaryQuestions(String question) throws Exception {
        horillaHasData();
        JsonNode body = askBody(question);
        assertThat(body.path("intent").asString()).isNotEqualTo("other_person");
        assertThat(body.path("reply").asString()).isNotEqualTo(Replies.NOT_ALLOWED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Show Ravi's leave", "what is Priya's leave balance?"})
    void possessiveNamesHorillaDoesNotShowAreRefused(String question) throws Exception {
        horillaHasData();
        JsonNode body = askBody(question);
        assertThat(body.path("intent").asString()).isEqualTo("other_person");
        assertThat(body.path("reply").asString()).isEqualTo(Replies.OWN_ONLY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Submit a leave request for two days next week", "Approve Maya's leave", "Cancel my leave"})
    void writeRequestsAreRefusedNotRun(String question) throws Exception {
        horillaHasData();
        JsonNode body = askBody(question);
        assertThat(body.path("reply").asString()).isEqualTo(Replies.READ_ONLY);
        assertThat(body.path("tools_used")).isEmpty();
        assertThat(HORILLA.seen()).allMatch(s -> s.method().equals("GET"));
    }
}
