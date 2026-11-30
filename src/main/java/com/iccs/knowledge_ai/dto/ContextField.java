package com.iccs.knowledge_ai.dto;

import java.util.List;

public record ContextField(

        String key,

        String label,

        String inputType,

        List<String> options

) {

    public ContextField {

        options = options == null
                ? List.of()
                : List.copyOf(options);
    }
}