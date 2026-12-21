package com.rerag.boot.api;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Conversation management endpoints; all authorization lives in {@link ConversationService}. */
@RestController
@RequestMapping(path = "/api/v1/conversations", produces = MediaType.APPLICATION_JSON_VALUE)
public class ConversationController {

    private final ConversationService conversationService;

    public ConversationController(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    @PostMapping
    public ResponseEntity<ConversationCreateResponse> create(
            @RequestHeader(name = "X-User-Id", required = false) String userId,
            @Valid @RequestBody(required = false) ConversationCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(conversationService.create(userId, request));
    }

    @GetMapping("/{conversationId}/messages")
    public ConversationMessagesResponse messages(
            @RequestHeader(name = "X-User-Id", required = false) String userId,
            @PathVariable("conversationId") String conversationId) {
        return conversationService.listMessages(userId, conversationId);
    }

    @DeleteMapping("/{conversationId}")
    public ResponseEntity<Void> delete(
            @RequestHeader(name = "X-User-Id", required = false) String userId,
            @PathVariable("conversationId") String conversationId) {
        conversationService.delete(userId, conversationId);
        return ResponseEntity.noContent().build();
    }
}
