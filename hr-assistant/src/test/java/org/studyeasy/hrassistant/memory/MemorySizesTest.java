package org.studyeasy.hrassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;
import org.studyeasy.hrassistant.claude.HrTools;
import org.studyeasy.hrassistant.claude.PolicyTools;
import org.studyeasy.hrassistant.eval.Conversations;

/**
 * Measures, with this Java code's own local count, how large the first call is for the 20-question chat when nothing
 * is remembered, when the whole chat is sent, and with the memory and its 4,000-token budget. It writes
 * target/memory_sizes.md. These are LOCAL counts (characters / 2.4): the real token counts come from the real Claude.
 */
class MemorySizesTest {

    static final String ANSWER = "x".repeat(190); // a typical answer: 190 characters

    @Test
    void theFirstCallOfTheLongChatStaysWithinTheBudget() throws IOException {
        String rules = new ClassPathResource("prompts/system_v4.md").getContentAsString(StandardCharsets.UTF_8);
        StringBuilder tools = new StringBuilder();
        for (ToolCallback c : ToolCallbacks.from(new HrTools(null, null), new PolicyTools(null, null))) {
            tools.append(c.getToolDefinition().name()).append(c.getToolDefinition().description())
                    .append(c.getToolDefinition().inputSchema());
        }
        String fixed = rules + tools;
        int base = ChatContext.tokens(fixed);

        List<String> questions = Conversations.load().longChat();
        List<Turn> turns = new ArrayList<>();
        StringBuilder table = new StringBuilder("| Question | Memory off | Whole chat sent | With the budget |\n|---|---|---|---|\n");
        int largest = 0;
        for (int number = 1; number <= questions.size(); number++) {
            String question = questions.get(number - 1);
            Chat chat = new Chat(1, number > 1 ? new State("", List.of(), List.of("can't take Friday 18 December"))
                    : State.EMPTY, ChatContext.summarise(turns.subList(0, Math.max(0, turns.size() - 4))),
                    ChatContext.sendable(turns), turns.isEmpty() ? null : "policy");
            int off = base + ChatContext.tokens(question);
            int whole = off + turns.stream().mapToInt(t -> ChatContext.tokens(t.question() + t.reply())).sum();
            int built = ChatContext.build(chat, question, fixed, 4000).tokens();
            largest = Math.max(largest, built);
            assertThat(built).isLessThanOrEqualTo(4000);
            if (List.of(1, 5, 10, 20).contains(number)) {
                table.append("| %d | %,d | %,d | %,d |%n".formatted(number, off, whole, built));
            }
            turns.add(new Turn(number, question, ANSWER, "policy"));
        }
        String report = "Rules (system_v4.md): %,d characters. Tools: %,d characters. Together %,d counted tokens.%n%n"
                .formatted(rules.length(), tools.length(), base) + table
                + "%nLargest first call with the budget: %,d. The longest allowed question (2,000 characters) counts %,d.%n"
                        .formatted(largest, ChatContext.tokens("q".repeat(2000)));
        Files.writeString(Path.of("target", "memory_sizes.md"), report);
        assertThat(base).isLessThan(4000 - ChatContext.tokens("q".repeat(2000)));
    }
}
