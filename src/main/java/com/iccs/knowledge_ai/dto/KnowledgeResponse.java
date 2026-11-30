package com.iccs.knowledge_ai.dto;

public record KnowledgeResponse(
        Long id,
        String title,
        String fileName,
        String status,
        int chunkCount,
        boolean success,
        String message
) {
}