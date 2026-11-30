package com.iccs.knowledge_ai.dto;

import java.util.List;

public record ContextResolution(

        String mode,

        String message,

        List<ContextField> fields

) {

    public ContextResolution {

        fields = fields == null
                ? List.of()
                : List.copyOf(fields);
    }

    public boolean requiresContext() {

        return "CONTEXT_REQUIRED".equals(mode)
                && !fields.isEmpty();
    }

    public static ContextResolution direct() {

        return new ContextResolution(
                "DIRECT_ANSWER",
                "",
                List.of()
        );
    }
}