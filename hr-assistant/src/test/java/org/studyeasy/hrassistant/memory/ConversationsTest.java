package org.studyeasy.hrassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.studyeasy.hrassistant.support.FakePolicies.rule;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.studyeasy.hrassistant.eval.Conversations;
import org.studyeasy.hrassistant.eval.Conversations.Conversation;
import org.studyeasy.hrassistant.support.FakeTalk;
import org.studyeasy.hrassistant.support.FakeTalk.Line;
import org.studyeasy.hrassistant.support.FakeTalk.Step;
import org.studyeasy.hrassistant.support.PeopleApiTest;

/**
 * The fixed conversations, written before the memory code, played against a fake Claude through the real HTTP layer
 * and the real database (H2). The live run with the real Claude plays the same file: eval/ConversationRun.
 */
class ConversationsTest extends PeopleApiTest {

    static final Conversations.Document DOC = Conversations.load();

    static Stream<Arguments> all() {
        return DOC.conversations().stream().map(c -> Arguments.of(c.id() + " " + c.about(), c));
    }

    static String token(String who) {
        return switch (who) {
            case "jordan" -> JORDAN;
            case "ravi" -> RAVI;
            default -> MAYA;
        };
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("all")
    void conversation(String name, Conversation c) throws Exception {
        policies.finds(rule());
        Map<String, Line> lines = new HashMap<>();
        for (Conversations.Turn turn : c.turns()) {
            lines.put(turn.ask(), new Line(turn.steps().stream()
                    .map(s -> new Step(s.tool(), s.args().toString())).toList(), turn.says()));
        }
        claude.play(FakeTalk.play(lines));
        for (Conversations.Turn turn : c.turns().subList(0, c.turns().size() - 1)) {
            say(token(c.who()), turn.ask());
        }
        var last = say(token(c.who()), c.last().ask());
        String reply = last.reply();
        boolean askedClaude = last.told() != null;
        switch (c.kind()) {
            case "refuse", "team" -> {
                assertThat(askedClaude).as("never reaches Claude").isFalse();
                assertThat(c.judge(reply)).as(reply).isTrue();
            }
            default -> {
                assertThat(c.kind().equals("any") || askedClaude).as("Claude was asked").isTrue();
                if (!c.kind().equals("any")) {
                    assertThat(reply).isEqualTo(c.last().says().replaceFirst("^CITE ", ""));
                }
                for (String needed : askedClaude ? c.needs() : List.<String>of()) {
                    assertThat(last.told()).contains(needed);
                }
                for (Conversations.Turn turn : c.turns().subList(0, c.turns().size() - 1)) {
                    // Nothing Claude answered from a tool is repeated to it.
                    assertThat(turn.steps().isEmpty() || !last.told().contains(turn.says().replaceFirst("^CITE ", "")))
                            .as(turn.says()).isTrue();
                }
                if (c.kind().equals("ask")) {
                    assertThat(last.told()).isEqualTo(c.last().ask());
                }
            }
        }
    }

    @Test
    void theTeamQuestionIsAskedOfHorillaAgainWithTheRightsOfNow() throws Exception {
        say(JORDAN, "Who is on leave this week?");
        assertThat(say(JORDAN, "and next week?").reply()).contains("Ravi Kumar");
        jordanManages(false);
        assertThat(say(JORDAN, "and next week?").reply()).isEqualTo(org.studyeasy.hrassistant.assistant.Replies.NOT_ALLOWED);
        // And what was said about the team is never sent to Claude afterwards.
        claude.play(FakeTalk.play(Map.of()));
        var asked = say(JORDAN, "Is there something else I could plan for?");
        assertThat(asked.told()).doesNotContain("Ravi").doesNotContain("on leave");
        assertThat(column("state", JORDAN_ID)).doesNotContain("Ravi");
        assertThat(column("summary", JORDAN_ID)).doesNotContain("Ravi");
    }
}
