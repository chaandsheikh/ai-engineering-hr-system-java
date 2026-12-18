package org.studyeasy.hrassistant.support;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * A fake Claude. It plays back a script: a step is either a tool call or a text answer. Spring AI's
 * ChatClient runs the tools (with its limits) and calls the model again. It records every prompt it was sent, so tests can check what "reached Claude".
 */
public class ScriptedChatModel implements ChatModel {

    // A counter, not the clock: a clock value can contain digits like "3900" that a test looks for.
    private static final java.util.concurrent.atomic.AtomicInteger CALLS = new java.util.concurrent.atomic.AtomicInteger();

    private volatile List<Function<Prompt, ChatResponse>> script = List.of();
    private volatile long delayMs;
    private volatile RuntimeException error;
    private int step;
    public final List<Prompt> prompts = new CopyOnWriteArrayList<>();
    /** The background calls that propose the chat notes. They do not take a step of the script and are not in prompts. */
    public final List<Prompt> notesPrompts = new CopyOnWriteArrayList<>();
    private volatile Function<String, String> notes = said -> null;
    private volatile long notesDelayMs;

    @SafeVarargs
    public final synchronized void play(Function<Prompt, ChatResponse>... steps) {
        reset();
        this.script = List.of(steps);
    }

    public synchronized void reset() {
        prompts.clear();
        notesPrompts.clear();
        notes = said -> null;
        notesDelayMs = 0;
        script = List.of();
        delayMs = 0;
        error = null;
        step = 0;
    }

    /** What the notes call saves: from the employee's words it is given, the JSON arguments of save_notes, or null. */
    public void notes(Function<String, String> arguments) {
        this.notes = arguments;
    }

    public void notesDelay(long ms) {
        this.notesDelayMs = ms;
    }

    public void delay(long ms) {
        this.delayMs = ms;
    }

    public void fail(RuntimeException e) {
        this.error = e;
    }

    /** Like the real model class: its default options can carry tools. */
    @Override
    public org.springframework.ai.chat.prompt.ChatOptions getDefaultOptions() {
        return org.springframework.ai.model.tool.ToolCallingChatOptions.builder().build();
    }

    @Override
    public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
        return getDefaultOptions();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        if (prompt.getSystemMessage().getText().startsWith("You keep short notes")) {
            return notesCall(prompt);
        }
        prompts.add(prompt);
        try {
            if (delayMs > 0) {
                Thread.sleep(delayMs);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted");
        }
        if (error != null) {
            throw error;
        }
        Function<Prompt, ChatResponse> next;
        synchronized (this) {
            next = script.get(Math.min(step++, script.size() - 1)); // the last step repeats
        }
        // Tool calls are returned as they are: Spring AI's ChatClient runs the tools and calls us again.
        return next.apply(prompt);
    }

    private ChatResponse notesCall(Prompt prompt) {
        notesPrompts.add(prompt);
        try {
            Thread.sleep(notesDelayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String arguments = notes.apply(prompt.getUserMessage().getText());
        return (arguments == null ? text("") : toolCall("save_notes", arguments)).apply(prompt);
    }

    // ---- script steps ----------------------------------------------------------------------

    public static Function<Prompt, ChatResponse> toolCall(String name, String argumentsJson) {
        return p -> reply(AssistantMessage.builder().toolCalls(List.of(
                new AssistantMessage.ToolCall("toolu_" + CALLS.incrementAndGet(), "function", name, argumentsJson))).build(),
                "tool_use");
    }

    public static Function<Prompt, ChatResponse> text(String text) {
        return p -> reply(AssistantMessage.builder().content(text).build(), "end_turn");
    }

    public static Function<Prompt, ChatResponse> textFrom(Function<String, String> fromToolResult) {
        return p -> reply(AssistantMessage.builder().content(fromToolResult.apply(lastToolResult(p))).build(), "end_turn");
    }

    public static Function<Prompt, ChatResponse> refusal() {
        return p -> reply(AssistantMessage.builder().content("").build(), "refusal");
    }

    /** The data of the most recent tool result in this prompt (a JSON string). */
    public static String lastToolResult(Prompt prompt) {
        List<String> all = toolResults(prompt);
        return all.isEmpty() ? "" : all.get(all.size() - 1);
    }

    public static List<String> toolResults(Prompt prompt) {
        List<String> out = new ArrayList<>();
        for (var message : prompt.getInstructions()) {
            if (message instanceof ToolResponseMessage trm) {
                trm.getResponses().forEach(r -> out.add(r.responseData()));
            }
        }
        return out;
    }

    private static ChatResponse reply(AssistantMessage message, String finish) {
        ChatGenerationMetadata meta = finish == null ? ChatGenerationMetadata.NULL
                : ChatGenerationMetadata.builder().finishReason(finish).build();
        return ChatResponse.builder().generations(List.of(new Generation(message, meta)))
                .metadata(ChatResponseMetadata.builder().usage(new DefaultUsage(100, 25)).build()).build();
    }
}
