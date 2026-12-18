package org.studyeasy.hrassistant.claude;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.memory.ChatContext;
import org.studyeasy.hrassistant.memory.NotesRules.Proposal;
import org.studyeasy.hrassistant.memory.NotesWriter;
import org.studyeasy.hrassistant.memory.State;
import org.studyeasy.hrassistant.memory.Turn;

/**
 * The background call that proposes the notes of a chat. Claude sees the notes so far and the employee's own new
 * words, never an answer. It calls save_notes once; that call ends the loop (returnDirect), so this is one model
 * call. Nobody waits for it.
 */
@Component
public class ClaudeNotes implements NotesWriter {

    private static final Logger log = LoggerFactory.getLogger(ClaudeNotes.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final String PROMPT = load("prompts/notes_v1.md");

    private final ChatClient chatClient;
    private final AssistantProperties.Claude settings;

    public ClaudeNotes(ChatClient.Builder builder, AssistantProperties props) {
        this.chatClient = builder.build();
        this.settings = props.claude();
    }

    @Override
    public Optional<Proposal> propose(State notes, List<Turn> newTurns, int employeeId) {
        if (!settings.active()) {
            return Optional.empty();
        }
        AtomicReference<Proposal> saved = new AtomicReference<>();
        ToolCallback save = saveNotes(saved);
        String said = String.join("\n", newTurns.stream()
                .map(t -> "<message>" + ChatContext.inert(t.question()) + "</message>").toList());
        String text = "<notes>" + notes.json() + "</notes>\n" + said;
        long started = System.nanoTime();
        String outcome = "error";
        ChatResponse response = null;
        try {
            response = chatClient.prompt()
                    .system(PROMPT)
                    .user(text)
                    .toolCallbacks(save)
                    .options(AnthropicChatOptions.builder()
                            .model(settings.model())
                            .maxTokens(400)
                            .effort(com.anthropic.models.messages.OutputConfig.Effort.of("low"))
                            .maxRetries(0)
                            .timeout(TIMEOUT))
                    .call()
                    .chatResponse();
            outcome = saved.get() == null ? "nothing" : "noted";
        } catch (RuntimeException e) {
            outcome = e.getClass().getSimpleName();
        } finally {
            // Counts and timing only. Never the notes or the employee's words.
            log.info("notes employee={} outcome={} turns={} tokens_in={} tokens_out={} ms={}", employeeId, outcome,
                    newTurns.size(), tokens(response, true), tokens(response, false),
                    (System.nanoTime() - started) / 1_000_000);
        }
        return Optional.ofNullable(saved.get());
    }

    /** The one tool of this call: its arguments are the proposal, and calling it ends the call (returnDirect). */
    static ToolCallback saveNotes(AtomicReference<Proposal> saved) {
        return FunctionToolCallback
                .<Proposal, String>builder("save_notes", proposal -> {
                    saved.set(proposal);
                    return "saved";
                })
                .description("Saves the notes about this chat.")
                .inputType(Proposal.class)
                .toolMetadata(ToolMetadata.builder().returnDirect(true).build())
                .build();
    }

    private static int tokens(ChatResponse response, boolean input) {
        if (response == null || response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            return 0;
        }
        Integer n = input ? response.getMetadata().getUsage().getPromptTokens()
                : response.getMetadata().getUsage().getCompletionTokens();
        return n == null ? 0 : n;
    }

    private static String load(String path) {
        try (var in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
