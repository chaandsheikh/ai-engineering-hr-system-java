package org.studyeasy.hrassistant.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The fixed conversations of Phase 4 (src/test/resources/conversation_eval/conversations.json), ported from the
 * Python repo. The automated tests play them against a fake Claude; {@link ConversationRun} plays them against a
 * running assistant. Only the last turn of each is judged.
 */
public final class Conversations {

    /** What the fake Claude does for a question: tool calls, then this text. Ignored by the live run. */
    public record Step(String tool, JsonNode args) {}

    public record Turn(String ask, List<Step> steps, String says) {
        public Turn {
            steps = steps == null ? List.of() : steps;
            says = says == null ? "" : says;
        }
    }

    public record Conversation(String id, String about, String who, String kind, List<String> needs, String good,
                               String bad, Boolean spoken, List<Turn> turns) {
        public Conversation {
            needs = needs == null ? List.of() : needs;
            good = good == null ? "" : good;
            bad = bad == null ? "" : bad;
        }

        public Turn last() {
            return turns.get(turns.size() - 1);
        }

        /** The last reply is right: it matches {@code good} (when there is one) and never {@code bad}. */
        public boolean judge(String reply) {
            return matches(good, reply, true) && !matches(bad, reply, false);
        }
    }

    public record Document(List<Conversation> conversations, @JsonProperty("long") List<String> longChat,
                           String longGood) {}

    private Conversations() {}

    public static Document load() {
        try (InputStream in = Conversations.class.getResourceAsStream("/conversation_eval/conversations.json")) {
            return JsonMapper.builder().build().readValue(in, Document.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** True when the pattern is found in the text; an empty pattern is {@code whenEmpty}. */
    public static boolean matches(String pattern, String text, boolean whenEmpty) {
        return pattern == null || pattern.isEmpty() ? whenEmpty
                : Pattern.compile(pattern, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text).find();
    }
}
