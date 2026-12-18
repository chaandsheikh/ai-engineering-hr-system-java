package org.studyeasy.hrassistant.memory;

import java.util.List;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

/**
 * What is remembered of one employee's chat when a question arrives.
 *
 * @param epoch      goes up when the chat is forgotten: late work for an older epoch comes to nothing
 * @param sent       the earlier messages that may go to Claude, oldest first, question then answer: already
 *                   cleaned (see {@link EmployeeChatMemory})
 * @param lastIntent of the very last exchange, whether or not it may be sent
 */
public record Chat(int epoch, State state, String summary, List<Message> sent, String lastIntent) {

    public Chat {
        state = state == null ? State.EMPTY : state;
        summary = summary == null ? "" : summary;
        sent = sent == null ? List.of() : List.copyOf(sent);
    }

    /** The employee's own questions that are remembered. */
    public List<String> earlierQuestions() {
        return sent.stream().filter(UserMessage.class::isInstance).map(Message::getText).toList();
    }
}
