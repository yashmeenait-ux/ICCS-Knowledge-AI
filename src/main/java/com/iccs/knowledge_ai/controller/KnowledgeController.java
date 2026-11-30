
package com.iccs.knowledge_ai.controller;

import com.iccs.knowledge_ai.dto.ChatRequest;
import com.iccs.knowledge_ai.dto.KnowledgeResponse;
import com.iccs.knowledge_ai.dto.RagResponse;

import com.iccs.knowledge_ai.entity.KnowledgeSource;

import com.iccs.knowledge_ai.service.KnowledgeIngestionService;
import com.iccs.knowledge_ai.service.RagService;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/knowledge")
public class KnowledgeController {

    private final KnowledgeIngestionService ingestionService;
    private final RagService ragService;

    public KnowledgeController(
            KnowledgeIngestionService ingestionService,
            RagService ragService
    ) {

        this.ingestionService = ingestionService;
        this.ragService = ragService;
    }

    // Upload and process knowledge documents.

    @PostMapping(
            value = "/upload",
            consumes = "multipart/form-data"
    )
    public KnowledgeResponse upload(

            @RequestParam("title") String title,

            @RequestParam(
                    value = "keywords",
                    defaultValue = ""
            ) String keywords,

            @RequestParam(
                    value = "description",
                    defaultValue = ""
            ) String description,

            @RequestParam("file") MultipartFile file
    ) {

        return ingestionService.upload(
                title,
                keywords,
                description,
                file
        );
    }

    // Get all knowledge sources.

    @GetMapping
    public List<KnowledgeSource> getAll() {

        return ingestionService.getAll();
    }

    // Delete knowledge source.

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(
            @PathVariable Long id
    ) {

        ingestionService.delete(id);

        return Map.of(
                "success", true,
                "message", "Knowledge deleted successfully"
        );
    }

    // Existing intelligent RAG conversation.

    @PostMapping("/ask")
    public RagResponse ask(
            @Valid @RequestBody ChatRequest request
    ) {

        return ragService.ask(
                request.question(),
                request.history()
        );
    }
}
