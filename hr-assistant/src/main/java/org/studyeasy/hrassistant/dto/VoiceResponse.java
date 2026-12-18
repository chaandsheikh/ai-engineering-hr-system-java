package org.studyeasy.hrassistant.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** "answered": the transcript went through the normal chat path. "no_speech": nothing was recognised. */
public record VoiceResponse(
        String reply,
        String intent,
        UUID conversationId,
        boolean historySaved,
        String route,
        List<String> toolsUsed,
        List<Source> sources,
        String outcome,
        String transcript,
        Map<String, Object> card) {

    public static VoiceResponse answered(ChatResponse chat, String transcript) {
        return new VoiceResponse(chat.reply(), chat.intent(), chat.conversationId(), chat.historySaved(),
                chat.route(), chat.toolsUsed(), chat.sources(), "answered", transcript, chat.card());
    }

    public static VoiceResponse noSpeech(String reply) {
        return new VoiceResponse(reply, "no_speech", null, false, "rules", List.of(), List.of(), "no_speech", "", null);
    }
}
