
package com.iccs.knowledge_ai.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

public record ChatRequest(

        @NotBlank(message = "Question cannot be empty")
        @Size(max = 10000, message = "Question is too long")
        String question,

        @Valid
        @Size(max = 12)
        List<ChatMessage> history

) {

    public ChatRequest {

        history = history == null
                ? List.of()
                : List.copyOf(history);
    }

    public ChatRequest(String question) {
        this(question, List.of());
    }
}
