package org.studyeasy.hrassistant.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.studyeasy.hrassistant.support.ScriptedChatModel.textFrom;
import static org.studyeasy.hrassistant.support.ScriptedChatModel.toolCall;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.studyeasy.hrassistant.support.PgClaudeApiTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Claude's side with a scripted model, on real retrieval: it asks for Claude's own search words (queries.json),
 * receives the real rules, and cites the one that holds the deadline. Our code turns the label into a source.
 */
@Tag("pgvector")
class PolicyClaudePathTest extends PgClaudeApiTest {

    static final String QUESTION = "How many unused leave days can I carry over, and when must I use them?";
    static final String WORDS = "annual leave carry over unused days and deadline to use them";

    @Autowired
    JdbcClient jdbc;
    @Autowired
    PolicyStore store;
    @Autowired
    PolicySearch search;

    static final JsonMapper MAPPER = JsonMapper.builder().build();

    @BeforeEach
    void handbookIsPublished() throws Exception {
        PolicyFixtures fixtures = new PolicyFixtures(jdbc, store, search.embeddings());
        fixtures.clear();
        fixtures.add(PolicyFixtures.Spec.of("NW-HR-POL-001", "3.0").offices(PolicyFixtures.BOTH),
                PolicyFixtures.cut("handbook_v3.0.md"), true);
        PolicyLifeTest.employee(25, 7, "London", "Full-time", 1, "Maya");
    }

    /** Claude's answer: the sentence of the result that holds the deadline, cited by its label, as Claude would. */
    private static java.util.function.Function<String, String> citingTheDeadline(String needle) {
        return result -> {
            JsonNode results = MAPPER.readTree(result).path("data").path("results");
            for (JsonNode r : results) {
                if (r.path("text").asString().contains(needle)) {
                    return "Unused days must be used by " + needle + ". [" + r.path("id").asString() + "]";
                }
            }
            return "I could not tell.";
        };
    }

    @Test
    void mayaGetsTheLondonRuleAndAishaTheBerlinRule() throws Exception {
        claude.play(toolCall("search_hr_policies", "{\"query\":\"" + WORDS + "\"}"), textFrom(citingTheDeadline("30 June")));
        JsonNode maya = askBody(QUESTION);
        assertThat(maya.path("route").asString()).isEqualTo("claude");
        assertThat(maya.path("reply").asString()).isEqualTo("Unused days must be used by 30 June.");
        assertThat(maya.path("sources")).hasSize(1);
        assertThat(maya.path("sources").get(0).path("section").asString()).isEqualTo("4.3.2");
        // What Claude was handed knows Maya's office, and the Berlin rule is not in it.
        String result = org.studyeasy.hrassistant.support.ScriptedChatModel.lastToolResult(claude.prompts.get(1));
        assertThat(result).contains("\"office\":\"London\"").doesNotContain("section 4.3.3");

        PolicyLifeTest.employee(31, 9, "Berlin", "Part-time", 1, "Aisha");
        claude.play(toolCall("search_hr_policies", "{\"query\":\"" + WORDS + "\"}"), textFrom(citingTheDeadline("31 March")));
        JsonNode aisha = askBody(QUESTION);
        assertThat(aisha.path("reply").asString()).isEqualTo("Unused days must be used by 31 March.");
        assertThat(aisha.path("sources").get(0).path("section").asString()).isEqualTo("4.3.3");
        String berlin = org.studyeasy.hrassistant.support.ScriptedChatModel.lastToolResult(claude.prompts.get(claude.prompts.size() - 1));
        assertThat(berlin).doesNotContain("section 4.3.2");
    }

    @Test
    void aMadeUpLabelIsNotASource() throws Exception {
        claude.play(toolCall("search_hr_policies", "{\"query\":\"" + WORDS + "\"}"),
                textFrom(r -> "Use them by 30 June. [R99]"));
        JsonNode body = askBody(QUESTION);
        assertThat(body.path("sources")).isEmpty();
        assertThat(body.path("reply").asString()).contains("can't find that");
    }
}
