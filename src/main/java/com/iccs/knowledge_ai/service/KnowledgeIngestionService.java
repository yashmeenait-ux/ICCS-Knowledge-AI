package com.iccs.knowledge_ai.service;

import com.iccs.knowledge_ai.dto.KnowledgeResponse;
import com.iccs.knowledge_ai.entity.KnowledgeSource;
import com.iccs.knowledge_ai.repository.KnowledgeSourceRepository;

import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.data.segment.TextSegment;
import java.util.ArrayList;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.InputStream;
import java.util.List;
import java.util.Locale;

@Service
public class KnowledgeIngestionService {

    private static final Logger log =
            LoggerFactory.getLogger(
                    KnowledgeIngestionService.class
            );

    @Value("${knowledge.ingestion.batch-size:32}")
    private int batchSize = 32;

    private final KnowledgeSourceRepository repository;
    private final EmbeddingModel embeddingModel;
    private final JdbcTemplate jdbcTemplate;
    private final DocumentExtractionService extractionService;
    private final ContextAwareChunkingService chunkingService;
    private final DocumentQualityService qualityService;

    public KnowledgeIngestionService(
            KnowledgeSourceRepository repository,
            EmbeddingModel embeddingModel,
            JdbcTemplate jdbcTemplate,
            DocumentExtractionService extractionService,
            ContextAwareChunkingService chunkingService,
            DocumentQualityService qualityService
    ) {

        this.repository = repository;
        this.embeddingModel = embeddingModel;
        this.jdbcTemplate = jdbcTemplate;
        this.extractionService = extractionService;
        this.chunkingService = chunkingService;
        this.qualityService = qualityService;
    }

    // ==========================================
    // DOCUMENT UPLOAD
    // ==========================================

    @Transactional
    public KnowledgeResponse upload(
            String title,
            String keywords,
            String description,
            MultipartFile file
    ) {

        long started = System.nanoTime();
        validateUpload(title, file);

        String cleanTitle = title.strip();
        String fileName = file.getOriginalFilename();

        log.info(
                "Starting document ingestion: {}",
                cleanTitle
        );

        try (InputStream inputStream =
                     file.getInputStream()) {

            long stage = System.nanoTime();
            // STEP 1: EXTRACT DOCUMENT

            var pages =
                    extractionService.extractPdf(
                            inputStream
                    );

            if (pages.isEmpty()) {

                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Document contains no pages"
                );
            }

            log.info("Extraction completed in {} ms", elapsed(stage));
            stage = System.nanoTime();
            // STEP 2: VALIDATE EXTRACTION

            var quality =
                    qualityService.validate(pages);

            log.info(
                    "Quality report: passed={}, pages={}, "
                    + "native={}, OCR={}, empty={}, issues={}",
                    quality.passed(),
                    quality.totalPages(),
                    quality.textPages(),
                    quality.ocrPages(),
                    quality.emptyPages(),
                    quality.issues().size()
            );

            log.info("Quality validation completed in {} ms", elapsed(stage));
            stage = System.nanoTime();
            // STEP 3: GENERATE CHUNKS

            var chunks =
                    chunkingService.generateChunks(
                            cleanTitle,
                            pages
                    );

            if (chunks.isEmpty()) {

                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Document contains no indexable content"
                );
            }

            log.info("Chunk generation completed in {} ms", elapsed(stage));
            // STEP 4: REGISTER SOURCE

            KnowledgeSource source =
                    new KnowledgeSource();

            source.setTitle(cleanTitle);
            source.setKeywords(keywords);
            source.setDescription(description);
            source.setFileName(fileName);
            source.setStatus("PROCESSING");
            source.setChunkCount(0);

            source = repository.saveAndFlush(source);

            // STEP 5: STORE CHUNKS AND EMBEDDINGS

            int index = 0;
            int limit = Math.max(1, Math.min(128, batchSize));
            String prefix = "Title: " + cleanTitle + "\n"
                    + "Keywords: " + safe(keywords) + "\n"
                    + "Description: " + safe(description) + "\n";
            long embeddingMs = 0, databaseMs = 0;
            for (int start = 0; start < chunks.size();) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException("Ingestion interrupted");
                }
                int end = start + Math.min(limit, chunks.size() - start);
                var batch = chunks.subList(start, end);
                List<TextSegment> segments = batch.stream()
                        .map(chunk -> TextSegment.from(prefix + chunk.content()))
                        .toList();
                stage = System.nanoTime();
                var embeddings = embeddingModel.embedAll(segments).content();
                embeddingMs += elapsed(stage);
                if (embeddings == null || embeddings.size() != batch.size()) {
                    throw new IllegalStateException("Embedding batch size mismatch");
                }
                List<Object[]> arguments = new ArrayList<>(batch.size());
                for (int i = 0; i < batch.size(); i++) {
                    float[] vector = embeddings.get(i).vector();
                    validateVector(vector);
                    arguments.add(new Object[]{source.getId(), index + i,
                            batch.get(i).content(), toVector(vector)});
                }
                stage = System.nanoTime();
                int[] counts = jdbcTemplate.batchUpdate("""
                    INSERT INTO knowledge_chunks
                    (source_id, chunk_index, content, embedding)
                    VALUES (?, ?, ?, CAST(? AS vector))
                    """, arguments);
                databaseMs += elapsed(stage);
                if (counts.length != batch.size()) {
                    throw new IllegalStateException("Database batch size mismatch");
                }
                for (int count : counts) {
                    if (count != 1 && count != Statement.SUCCESS_NO_INFO) {
                        throw new IllegalStateException("Chunk insert failed: " + count);
                    }
                }
                index += batch.size();
                start = end;
            }
            log.info("Ingestion stages: chunks={}, batchSize={}, embeddingMs={}, databaseMs={}",
                    index, limit, embeddingMs, databaseMs);

            // STEP 6: APPLY QUALITY GATE

            String status =
                    quality.passed()
                            ? "READY"
                            : "REVIEW_REQUIRED";

            source.setStatus(status);
            source.setChunkCount(index);

            repository.save(source);

            String message;

            if (quality.passed()) {

                message =
                        "Document indexed successfully";

            } else {

                message =
                        "Document stored but excluded from "
                        + "chatbot retrieval. "
                        + String.join("; ", quality.issues());

                log.warn(
                        "Document requires review: "
                        + "sourceId={}, issues={}",
                        source.getId(),
                        quality.issues()
                );
            }

            log.info(
                    "Ingestion completed: "
                    + "sourceId={}, status={}, chunks={}",
                    source.getId(),
                    status,
                    index
            );

            log.info("Total ingestion processing time: {} ms", elapsed(started));
            return new KnowledgeResponse(
                    source.getId(),
                    source.getTitle(),
                    source.getFileName(),
                    status,
                    index,
                    true,
                    message
            );

        } catch (ResponseStatusException e) {

            throw e;

        } catch (InterruptedException e) {

            Thread.currentThread().interrupt();

            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Document processing interrupted",
                    e
            );

        } catch (Exception e) {

            log.error(
                    "Document ingestion failed",
                    e
            );

            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Document processing failed",
                    e
            );
        }
    }

    // ==========================================
    // UPLOAD VALIDATION
    // ==========================================

    private void validateUpload(
            String title,
            MultipartFile file
    ) {

        if (title == null
                || title.isBlank()
                || title.length() > 255) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "A valid knowledge title is required"
            );
        }

        if (file == null || file.isEmpty()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Please upload a valid document"
            );
        }

        String name = file.getOriginalFilename();

        if (name == null
                || name.length() > 255
                || !name.toLowerCase(Locale.ROOT)
                        .endsWith(".pdf")) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Please upload a PDF document"
            );
        }
    }

    // ==========================================
    // EMBEDDING VALIDATION
    // ==========================================

    private void validateVector(float[] vector) {

        if (vector == null || vector.length != 384) {

            throw new IllegalStateException(
                    "Invalid embedding dimensions"
            );
        }

        double squaredNorm = 0;
        for (float value : vector) {

            if (!Float.isFinite(value)) {

                throw new IllegalStateException(
                        "Embedding contains invalid values"
                );
            }
            squaredNorm += (double) value * value;
        }
        if (squaredNorm == 0) {
            throw new IllegalStateException("Embedding is a zero vector");
        }
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    // ==========================================
    // GET ALL SOURCES
    // ==========================================

    public List<KnowledgeSource> getAll() {

        return repository
                .findAllByOrderByCreatedAtDesc();
    }

    // ==========================================
    // DELETE SOURCE
    // ==========================================

    @Transactional
    public void delete(Long id) {

        if (!repository.existsById(id)) {

            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Knowledge source not found"
            );
        }

        repository.deleteById(id);

        log.info(
                "Knowledge source deleted: {}",
                id
        );
    }

    private String safe(String value) {

        return value == null ? "" : value;
    }

    // ==========================================
    // PGVECTOR CONVERSION
    // ==========================================

    public static String toVector(float[] vector) {

        StringBuilder result =
                new StringBuilder("[");

        for (int i = 0; i < vector.length; i++) {

            if (i > 0) {
                result.append(",");
            }

            result.append(vector[i]);
        }

        return result.append("]").toString();
    }
}