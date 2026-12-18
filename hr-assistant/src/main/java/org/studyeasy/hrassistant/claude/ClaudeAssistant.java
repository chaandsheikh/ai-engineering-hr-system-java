package org.studyeasy.hrassistant.claude;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.studyeasy.hrassistant.memory.Chat;
import org.studyeasy.hrassistant.memory.ChatContext;
import org.studyeasy.hrassistant.memory.Figures;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.studyeasy.hrassistant.assistant.Answer;
import org.studyeasy.hrassistant.assistant.IntentDetector;
import org.studyeasy.hrassistant.assistant.PolicyAnswers;
import org.studyeasy.hrassistant.assistant.Replies;
import org.studyeasy.hrassistant.dto.Source;
import org.studyeasy.hrassistant.policy.PolicySearcher;
import org.studyeasy.hrassistant.policy.PolicySearcher.Hit;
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

    public static final String PROMPT_VERSION = "system_v4";

    // The model in use does not accept a forced tool choice, so it is asked, and checked.
    private static final String SEARCH_FIRST = "\n\nThis question is about company policy: call "
            + PolicyAnswers.SEARCH + " now, together with any other tool it needs.";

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
    private final int tokenBudget;
    private final HorillaData data;
    private final PolicySearcher policies;
    private final PolicyAnswers policyAnswers;
    private final IntentDetector intents;
    private final String systemPrompt = loadPrompt();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    @Autowired
    public ClaudeAssistant(ChatClient.Builder builder, AssistantProperties props, HorillaData data,
                           PolicySearcher policies, PolicyAnswers policyAnswers, IntentDetector intents) {
        this(builder.build(), props, data, policies, policyAnswers, intents);
    }

    /** Used by tests, with a ChatClient that sits on a fake model. */
    public ClaudeAssistant(ChatClient chatClient, AssistantProperties props, HorillaData data,
                           PolicySearcher policies, PolicyAnswers policyAnswers, IntentDetector intents) {
        this.chatClient = chatClient;
        this.settings = props.claude();
        this.tokenBudget = props.contextTokenBudget();
        this.data = data;
        this.policies = policies;
        this.policyAnswers = policyAnswers;
        this.intents = intents;
    }

    /** False without a key (or when switched off): the assistant then runs on the Phase 1 rules only. */
    public boolean enabled() {
        return settings.active();
    }

    public Answer answer(CurrentUser user, String message) {
        return answer(user, message, null);
    }

    /** {@code chat} is what is remembered of this employee's chat, or null: then Claude gets the question alone. */
    public Answer answer(CurrentUser user, String message, Chat chat) {
        long started = System.nanoTime();
        HrTools tools = new HrTools(data, user);
        PolicyTools search = new PolicyTools(policies, user);
        // A policy question must search first, and its answer must cite what that search returned.
        boolean policy = intents.isPolicyQuestion(message);
        boolean aboutRules = policy || AnswerChecks.continuesRules(message, chat, intents);
        boolean follows = intents.isFollowUp(message) || intents.isRecall(message);
        String system = systemPrompt + (aboutRules ? SEARCH_FIRST : "");
        // The context is built in one place: rules and tools are counted, then the notes and the chat are fitted in.
        ToolCallback[] callbacks = ToolCallbacks.from(tools, search);
        ChatContext.Context told = ChatContext.build(chat, message, system + toolText(callbacks), tokenBudget);
        Duration deadline = Duration.ofMillis((long) (settings.deadlineSeconds() * 1000));
        String outcome = "error";
        ChatResponse response = null;
        try {
            Future<ChatResponse> call = executor.submit(() -> chatClient.prompt()
                    .system(system)
                    .user(told.text())
                    .toolCallbacks(callbacks)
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
            List<String> used = usedBy(tools, search);
            if (policy && !search.searched()) {
                outcome = "no_search";
                throw new ClaudeFailure("no_search"); // our own search answers instead
            }
            boolean nothing = used.isEmpty() && !tools.refused() && !search.refused() && !follows;
            if (nothing && intents.detect(message).equals("unknown")) {
                // Claude answered from nothing. If a policy clearly does answer, quote it.
                Answer quoted = policyAnswers.answer(user, message);
                if (!quoted.sources().isEmpty()) {
                    outcome = "quoted";
                    return quoted.withRoute("rules_fallback");
                }
            }
            List<Hit> cited = search.cited(text);
            String shown = PolicyTools.clean(text);
            boolean unfounded = used.isEmpty()
                    ? AnswerChecks.unfounded(shown, message, Figures.saidByEmployee(chat, message), aboutRules,
                            follows, intents)
                    : cited.isEmpty() && needsSource(policy, used);
            if (unfounded) {
                outcome = "no_source";
                if (follows && used.isEmpty()) {
                    return new Answer(Replies.ASK_IN_FULL, "unclear", "claude", used);
                }
                String reply = PolicyAnswers.nothingFound(search.lastSearch());
                if (used.contains("get_my_leave_balance")) {
                    reply = Replies.balances(data.leaveBalances(user)) + " " + reply;
                }
                return new Answer(reply, "policy", "claude", used);
            }
            String intent = cited.isEmpty()
                    ? used.stream().map(TOOL_INTENTS::get).filter(Objects::nonNull).findFirst().orElse("claude_text")
                    : "policy";
            outcome = "answered";
            List<Source> sources = cited.stream().map(PolicyAnswers::sourceOf).distinct().toList();
            return new Answer(shown, intent, "claude", used, sources);
        } finally {
            // Counts, timing and tool names only. Never the question, the answer or any HR data.
            log.info("claude outcome={} tools={} tokens_in={} tokens_out={} ms={} context={} turns={} summary={} "
                            + "prompt={} model={}", outcome, toolNames(tools, search), tokens(response, true),
                    tokens(response, false), (System.nanoTime() - started) / 1_000_000, told.tokens(), told.turns(),
                    told.summary().length(), PROMPT_VERSION, settings.model());
        }
    }

    /**
     * An answer built on tools that must not be shown without a valid source: to a policy question, or from a
     * search alone. (An answer with no tool at all is judged by {@link AnswerChecks}.)
     */
    static boolean needsSource(boolean policy, List<String> used) {
        return policy || used.stream().allMatch(t -> t.equals(PolicyAnswers.SEARCH));
    }

    /** The size of the tool definitions Claude is sent, for the token count. */
    private static String toolText(ToolCallback[] callbacks) {
        StringBuilder text = new StringBuilder();
        for (ToolCallback c : callbacks) {
            text.append(c.getToolDefinition().name()).append(c.getToolDefinition().description())
                    .append(c.getToolDefinition().inputSchema());
        }
        return text.toString();
    }

    private static List<String> usedBy(HrTools tools, PolicyTools search) {
        List<String> used = new ArrayList<>(tools.used());
        if (search.searched()) {
            used.add(PolicyAnswers.SEARCH);
        }
        return used;
    }

    private static String toolNames(HrTools tools, PolicyTools search) {
        List<String> used = usedBy(tools, search);
        return used.isEmpty() ? "-" : String.join(",", used);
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
