package com.iccs.knowledge_ai.controller;

import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;

import com.iccs.knowledge_ai.dto.ChatRequest;
import com.iccs.knowledge_ai.dto.ChatResponse;
import com.iccs.knowledge_ai.service.GroqService;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final GroqService groqService;

    public ChatController(GroqService groqService) {
        this.groqService = groqService;
    }

    @PostMapping
    public ChatResponse chat(
            @Valid @RequestBody ChatRequest request) {

        return groqService.chat(request.question());
    }
}