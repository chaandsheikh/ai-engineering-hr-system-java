package org.studyeasy.hrassistant.claude;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.studyeasy.hrassistant.assistant.Answer;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.horilla.HorillaData;
import org.studyeasy.hrassistant.horilla.HorillaException;

/**
 * Phase 2: Claude picks approved read-only tools (see {@link HrTools}), our code runs them as the
 * user, and Claude words the answer from the tool results only. Only the question and the minimal
 * tool results go to Claude: no token, secret, name or id of the user.
 */
@Service
public class ClaudeAssistant {

    private static final Logger log = LoggerFactory.getLogger(ClaudeAssistant.class);

    public static final String PROMPT_VERSION = "system_v2";

    /** Claude could not give a usable answer (no answer, refusal, limit, outage). The rules answer instead. */
    public static class ClaudeFailure extends RuntimeException {
        public ClaudeFailure(String reason) {
            super(reason);
        }
    }

    private static final Map<String, String> TOOL_INTENTS = Map.of(
            "get_my_leave_balance", "my_leave_balance",
            "get_my_leave_requests", "my_leave_requests",
            "get_my_profile", "my_profile",
            "get_my_attendance", "my_attendance",
            "plan_leave", "plan_leave");

    private final ChatClient chatClient;
    private final AssistantProperties.Claude settings;
    private final HorillaData data;
    private final String systemPrompt = loadPrompt();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    @Autowired
    public ClaudeAssistant(ChatClient.Builder builder, AssistantProperties props, HorillaData data) {
        this(builder.build(), props, data);
    }

    /** Used by tests, with a ChatClient that sits on a fake model. */
    public ClaudeAssistant(ChatClient chatClient, AssistantProperties props, HorillaData data) {
        this.chatClient = chatClient;
        this.settings = props.claude();
        this.data = data;
    }

    /** False without a key (or when switched off): the assistant then runs on the Phase 1 rules only. */
    public boolean enabled() {
        return settings.active();
    }

    public Answer answer(CurrentUser user, String message) {
        long started = System.nanoTime();
        HrTools tools = new HrTools(data, user);
        Duration deadline = Duration.ofMillis((long) (settings.deadlineSeconds() * 1000));
        String outcome = "error";
        ChatResponse response = null;
        try {
            Future<ChatResponse> call = executor.submit(() -> chatClient.prompt()
                    .system(systemPrompt)
                    .user(message)
                    .tools(tools)
                    .options(AnthropicChatOptions.builder()
                            .model(settings.model())
                            .maxTokens(settings.maxTokens())
                            .effort(effort(settings.effort()))
                            .maxRetries(0)
                            .timeout(deadline))
                    .call()
                    .chatResponse());
            try {
                response = call.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                call.cancel(true);
                outcome = "deadline";
                throw new ClaudeFailure("deadline");
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (hasCause(cause, ToolCallLimitExceededException.class)) {
                    // Spring AI stops the loop after spring.ai.tools.limits.max-total-tool-calls.
                    outcome = "max_rounds";
                    throw new ClaudeFailure("max_rounds");
                }
                if (hasCause(cause, HorillaException.class)) {
                    outcome = "horilla";
                    throw new ClaudeFailure("horilla");
                }
                outcome = "unavailable:" + cause.getClass().getSimpleName();
                throw new ClaudeFailure("unavailable");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ClaudeFailure("interrupted");
            }

            String finish = response.getResult() == null ? "" : String.valueOf(
                    response.getResult().getMetadata().getFinishReason());
            if (finish.equals(ToolCallLimitExceededException.FINISH_REASON)) {
                // Past the tool-call limit Spring AI ends the loop with a message of its own: not an answer.
                outcome = "max_rounds";
                throw new ClaudeFailure("max_rounds");
            }
            if (finish.equalsIgnoreCase("refusal")) {
                outcome = "refused";
                throw new ClaudeFailure("refused");
            }
            String text = response.getResult() == null || response.getResult().getOutput() == null ? ""
                    : String.valueOf(response.getResult().getOutput().getText()).strip();
            if (text.isEmpty() || text.equals("null") || finish.equalsIgnoreCase("max_tokens")) {
                outcome = finish.isEmpty() ? "empty" : finish;
                throw new ClaudeFailure(outcome);
            }
            String intent = tools.used().stream().map(TOOL_INTENTS::get).filter(java.util.Objects::nonNull)
                    .findFirst().orElse("claude_text");
            outcome = "answered";
            return new Answer(text, intent, "claude", tools.used());
        } finally {
            // Counts, timing and tool names only. Never the question, the answer or any HR data.
            log.info("claude outcome={} tools={} tokens_in={} tokens_out={} ms={} prompt={} model={}", outcome,
                    tools.used().isEmpty() ? "-" : String.join(",", tools.used()), tokens(response, true),
                    tokens(response, false), (System.nanoTime() - started) / 1_000_000, PROMPT_VERSION,
                    settings.model());
        }
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    private static int tokens(ChatResponse response, boolean input) {
        if (response == null || response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            return 0;
        }
        Integer n = input ? response.getMetadata().getUsage().getPromptTokens()
                : response.getMetadata().getUsage().getCompletionTokens();
        return n == null ? 0 : n;
    }

    private static com.anthropic.models.messages.OutputConfig.Effort effort(String name) {
        return com.anthropic.models.messages.OutputConfig.Effort.of(name == null ? "low" : name.toLowerCase());
    }

    private static String loadPrompt() {
        try (var in = new ClassPathResource("prompts/" + PROMPT_VERSION + ".md").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
