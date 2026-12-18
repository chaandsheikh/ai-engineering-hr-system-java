package org.studyeasy.hrassistant.support;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.studyeasy.hrassistant.assistant.IntentDetector;

/**
 * A fake Claude that plays its part of a conversation: for each question it asks for the listed tools in turn, then
 * says its text. It finds the question inside the notes block (chat memory) or as the whole message.
 */
public final class FakeTalk {

    /** One tool call: the name and the JSON arguments. */
    public record Step(String tool, String args) {}

    /** What Claude does for one question. A reply that starts with "CITE " cites the first policy result. */
    public record Line(List<Step> steps, String says) {}

    private static final String NOW = "The employee's question now:\n";
    private static final IntentDetector INTENTS = new IntentDetector();

    private FakeTalk() {}

    /** The question inside what Claude was sent. */
    public static String questionOf(Prompt prompt) {
        String sent = lastUserText(prompt);
        int at = sent.lastIndexOf(NOW);
        return at < 0 ? sent : sent.substring(at + NOW.length());
    }

    public static String lastUserText(Prompt prompt) {
        List<org.springframework.ai.chat.messages.Message> all = prompt.getInstructions();
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i) instanceof UserMessage user) {
                return user.getText();
            }
        }
        return "";
    }

    /** A script step that plays {@code lines} by question; any other question gets the balance, or a policy answer. */
    public static Function<Prompt, ChatResponse> play(Map<String, Line> lines) {
        return prompt -> {
            String question = questionOf(prompt);
            Line line = lines.getOrDefault(question, usual(question));
            int step = (int) prompt.getInstructions().stream().filter(ToolResponseMessage.class::isInstance).count();
            if (step < line.steps().size()) {
                Step next = line.steps().get(step);
                return ScriptedChatModel.toolCall(next.tool(), next.args()).apply(prompt);
            }
            String says = line.says();
            return ScriptedChatModel.text(says.startsWith("CITE ") ? says.substring(5) + " [R1]" : says).apply(prompt);
        };
    }

    public static Line usual(String question) {
        if (INTENTS.isPolicyQuestion(question)) {
            return new Line(List.of(new Step("search_hr_policies", "{\"query\":\"policy\"}")), "CITE So it is.");
        }
        return new Line(List.of(new Step("get_my_leave_balance", "{}")), "It is so.");
    }
}
