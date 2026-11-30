package com.iccs.knowledge_ai.dto;

public record ChatResponse(

        String answer,
        String model,
        boolean success

) {}