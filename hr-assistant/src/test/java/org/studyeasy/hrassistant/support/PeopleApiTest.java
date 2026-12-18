package org.studyeasy.hrassistant.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/**
 * Base for the chat-memory tests: Maya, Ravi and Jordan (Jordan manages them until told otherwise) signed in at a fake
 * Horilla, a fake Claude, a fake policy search, and a clock a test can move on.
 */
@Import({FakePolicies.Config.class, PeopleApiTest.Clocks.class})
public abstract class PeopleApiTest extends ClaudeApiTest {

    public static final String MAYA = People.MAYA;
    public static final String RAVI = People.RAVI;
    public static final String JORDAN = People.JORDAN;
    public static final int MAYA_ID = People.MAYA_ID;
    public static final int JORDAN_ID = People.JORDAN_ID;
    public static final int RAVI_ID = People.RAVI_ID;

    @TestConfiguration
    static class Clocks {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }

    @Autowired
    protected MutableClock clock;
    @Autowired
    protected FakePolicies policies;

    /** What Claude was sent for a question (the user message of its first call), or null if Claude was not asked. */
    public record Asked(JsonNode body, String told) {
        public String reply() {
            return body.path("reply").asString();
        }
    }

    @BeforeEach
    void people() {
        clock.real();
        policies.reset();
        People.signIn(HORILLA);
    }

    /** Jordan is Ravi's manager and sees his leave requests, or is not and gets a 403 from Horilla. */
    protected void jordanManages(boolean yes) {
        People.jordanManages(HORILLA, yes);
    }

    protected JsonNode chat(String token, String question) throws Exception {
        return json.readTree(mvc.perform(post("/v1/chat").header("X-Assistant-Secret", Data.SECRET)
                .header("X-Horilla-Token", token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":" + json.writeValueAsString(question) + "}"))
                .andReturn().getResponse().getContentAsString());
    }

    /** Asks as this person, waits for the notes to be saved, and says what Claude was sent. */
    protected Asked say(String token, String question) throws Exception {
        int before = claude.prompts.size();
        JsonNode body = chat(token, question);
        settleMemory();
        String told = claude.prompts.size() > before ? FakeTalk.lastUserText(claude.prompts.get(before)) : null;
        return new Asked(body, told);
    }

    protected String column(String column, int employeeId) {
        return jdbc.queryForObject("select " + column + " from chat_memory where horilla_employee_id = ?",
                String.class, employeeId);
    }
}
