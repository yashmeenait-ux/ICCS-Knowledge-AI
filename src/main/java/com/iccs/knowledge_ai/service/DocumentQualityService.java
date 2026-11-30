package com.iccs.knowledge_ai.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

@Service
public class DocumentQualityService {
    private static final Logger log = LoggerFactory.getLogger(DocumentQualityService.class);
    private static final Pattern PAGE_PREFIX = Pattern.compile("^Page\\s+(\\d+)\\s*[:,]\\s*", Pattern.CASE_INSENSITIVE);

    @Value("${knowledge.quality.enabled:true}")
    private boolean enabled = true;

    @Value("${knowledge.quality.require-ocr-review:true}")
    private boolean requireOcrReview = true;

    public record QualityReport(boolean passed, int totalPages, int textPages,
            int ocrPages, int emptyPages, List<String> issues) {
        public QualityReport {
            issues = issues == null ? List.of() : List.copyOf(issues);
        }
    }

    public QualityReport validate(List<DocumentExtractionService.ExtractedPage> pages) {
        if (pages == null || pages.isEmpty()) {
            return new QualityReport(false, 0, 0, 0, 0,
                    List.of("Document contains no pages"));
        }

        Set<String> critical = new LinkedHashSet<>();
        Set<String> review = new LinkedHashSet<>();
        Set<Integer> seen = new TreeSet<>();
        int textPages = 0, ocrPages = 0, emptyPages = 0;

        for (var page : pages) {
            if (page == null) {
                emptyPages++;
                critical.add("Missing extracted page");
                continue;
            }

            int number = page.pageNumber();
            String prefix = "Page " + number + ": ";
            if (number < 1 || number > pages.size()) {
                critical.add(prefix + "Page number outside expected range");
            }
            if (!seen.add(number)) {
                critical.add(prefix + "Duplicate page number");
            }

            // Never suppress an upstream extraction issue merely because OCR
            // confidence is high or the page contains readable text.
            if (page.issues() != null) {
                for (String issue : page.issues()) {
                    if (issue == null || issue.isBlank()) continue;
                    String normalized = issue.strip();
                    var matcher = PAGE_PREFIX.matcher(normalized);
                    if (matcher.find()) {
                        review.add(normalized);
                    } else {
                        review.add(prefix + normalized);
                    }
                }
            }

            String text = page.text();
            if (text == null || text.isBlank()) {
                emptyPages++;
                critical.add(prefix + "No readable content");
                continue;
            }

            String method = page.extractionMethod() == null ? "" :
                    page.extractionMethod().strip().toUpperCase(Locale.ROOT);
            switch (method) {
                case "TEXT" -> textPages++;
                case "OCR" -> {
                    ocrPages++;
                    if (requireOcrReview) review.add(prefix + "OCR verification required");
                }
                default -> critical.add(prefix + "Unknown extraction method: " + method);
            }

            if (text.indexOf('\uFFFD') >= 0 || text.indexOf('\u0000') >= 0) {
                critical.add(prefix + "Invalid characters detected");
            }
            if (text.contains("[MISSING]") || text.contains("[REVIEW]")) {
                critical.add(prefix + "Uncertain extracted content");
            }
        }

        // Assumes the extraction service returns every page, numbered from 1.
        for (int number = 1; number <= pages.size(); number++) {
            if (!seen.contains(number)) {
                critical.add("Page " + number + ": Missing from extraction sequence");
            }
        }

        Set<String> issues = new LinkedHashSet<>(critical);
        issues.addAll(review);

        // Fail closed: the legacy enabled flag cannot bypass unresolved
        // extraction issues. Explicit verification must happen upstream.
        boolean passed = emptyPages < pages.size() && issues.isEmpty();
        if (!enabled && !passed) {
            log.warn("Quality bypass requested but unresolved extraction issues remain");
        }
        log.info("Document quality: passed={}, pages={}, native={}, OCR={}, empty={}, critical={}, review={}",
                passed, pages.size(), textPages, ocrPages, emptyPages,
                critical.size(), review.size());

        return new QualityReport(passed, pages.size(), textPages, ocrPages,
                emptyPages, List.copyOf(issues));
    }
}