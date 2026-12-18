package org.studyeasy.hrassistant.web;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.studyeasy.hrassistant.auth.AuthInterceptor;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.dto.ChatRequest;
import org.studyeasy.hrassistant.dto.ChatResponse;

@RestController
public class ChatController {

    private final ChatService chat;

    public ChatController(ChatService chat) {
        this.chat = chat;
    }

    @PostMapping("/v1/chat")
    public ChatResponse chat(@RequestAttribute(AuthInterceptor.USER) CurrentUser user,
                             @Valid @RequestBody ChatRequest body) {
        return chat.answerAndSave(user, body.message().strip(), "text");
    }
}
