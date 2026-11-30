package com.iccs.knowledge_ai.dto;

import java.util.List;

public record RagResponse(

        String answer,

        boolean success,

        boolean knowledgeFound,

        List<Source> sources,

        String responseType,

        List<ContextField> requiredContext

) {

    // Backward-compatible constructor.
    // Existing RAG responses continue working.

    public RagResponse(
            String answer,
            boolean success,
            boolean knowledgeFound,
            List<Source> sources
    ) {

        this(
                answer,
                success,
                knowledgeFound,
                sources,
                "DIRECT_ANSWER",
                List.of()
        );
    }

    public RagResponse {

        sources = sources == null
                ? List.of()
                : List.copyOf(sources);

        requiredContext = requiredContext == null
                ? List.of()
                : List.copyOf(requiredContext);

        responseType = responseType == null
                ? "DIRECT_ANSWER"
                : responseType;
    }

    // Create a dynamic clarification response.

    public static RagResponse contextRequired(
            String message,
            List<ContextField> fields
    ) {

        return new RagResponse(
                message,
                true,
                false,
                List.of(),
                "CONTEXT_REQUIRED",
                fields
        );
    }

    public record Source(

            Long sourceId,

            String title,

            String fileName,

            int chunkIndex,

            double score

    ) {}
}