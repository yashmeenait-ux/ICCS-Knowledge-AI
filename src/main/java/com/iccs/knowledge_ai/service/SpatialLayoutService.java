package com.iccs.knowledge_ai.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.LinkedHashSet;
import java.util.Set;

@Service
public class SpatialLayoutService {

    private static final Logger log =
            LoggerFactory.getLogger(
                    SpatialLayoutService.class
            );

    // ==========================================
    // EXISTING LAYOUT THRESHOLDS
    // ==========================================

    private static final double ROW_TOLERANCE_FACTOR = 0.55;

    private static final double MINIMUM_ROW_TOLERANCE = 3.0;

    private static final double COLUMN_GAP_FACTOR = 3.5;

    private static final double DEFAULT_CHARACTER_WIDTH = 8.0;

    // ==========================================
    // EXISTING PUBLIC DATA STRUCTURE
    // ==========================================

    public record LayoutRow(
            int top,
            int bottom,
            List<DocumentExtractionService.OcrWord> words
    ) {

        public LayoutRow {

            words = words == null
                    ? List.of()
                    : List.copyOf(words);
        }
    }

    // ==========================================
    // INTERNAL ROW ACCUMULATOR
    // ==========================================

    private static final class RowAccumulator {

        private final List<DocumentExtractionService.OcrWord>
                words = new ArrayList<>();

        private double centerSum = 0;

        private double heightSum = 0;

        private int sequence;

        private int top = Integer.MAX_VALUE;

        private int bottom = Integer.MIN_VALUE;

        private void add(
                DocumentExtractionService.OcrWord word
        ) {

            words.add(word);

            centerSum += verticalCenter(word);

            heightSum += Math.max(1, word.height());

            top = Math.min(
                    top,
                    word.top()
            );

            bottom = Math.max(
                    bottom,
                    safeRight(word.top(), Math.max(1, word.height()))
            );
        }

        private double center() {

            return words.isEmpty()
                    ? 0
                    : centerSum / words.size();
        }

        private double averageHeight() {

            return words.isEmpty()
                    ? 0
                    : heightSum / words.size();
        }

        private LayoutRow toLayoutRow() {

            words.sort(
                    Comparator.comparingInt(
                            DocumentExtractionService
                                    .OcrWord::left
                    )
            );

            return new LayoutRow(
                    top,
                    bottom,
                    words
            );
        }
    }

    // ==========================================
    // RECONSTRUCT VISUAL ROWS
    // EXISTING PUBLIC METHOD PRESERVED
    // ==========================================

    public List<LayoutRow> reconstructRows(
            List<DocumentExtractionService.OcrWord> words
    ) {

        if (words == null || words.isEmpty()) {
            return List.of();
        }

        List<DocumentExtractionService.OcrWord> sorted =
                new ArrayList<>();

        int invalidWords = 0;

        for (var word : words) {

            if (word == null
                    || word.text() == null
                    || word.text().isBlank()) {

                invalidWords++;

                continue;
            }

            // Preserve recognized text even when
            // its coordinates are imperfect.

            sorted.add(word);
        }

        if (sorted.isEmpty()) {

            log.warn(
                    "No usable words available "
                    + "for spatial reconstruction"
            );

            return List.of();
        }

        // Preserve original vertical-center sorting.

        sorted.sort(
                Comparator.comparingDouble(
                        SpatialLayoutService::verticalCenter
                )
        );

        List<RowAccumulator> groups = new ArrayList<>();
        NavigableMap<Double, Set<RowAccumulator>> byCenter = new TreeMap<>();

        // ======================================
        // GROUP WORDS INTO VISUAL ROWS
        // ======================================

        for (var word : sorted) {

            RowAccumulator bestGroup = null;

            double bestDistance =
                    Double.MAX_VALUE;

            double wordCenter =
                    verticalCenter(word);

            double radius = Math.max(MINIMUM_ROW_TOLERANCE,
                    Math.max(1, word.height()) * ROW_TOLERANCE_FACTOR);
            for (var bucket : byCenter.subMap(wordCenter - radius, true,
                    wordCenter + radius, true).values()) {
              for (var group : bucket) {
                double center =
                        group.center();

                double averageHeight =
                        group.averageHeight();

                // Preserve the original tolerance
                // calculation and grouping behaviour.

                double tolerance = Math.max(
                        MINIMUM_ROW_TOLERANCE,
                        Math.min(
                                averageHeight,
                                word.height()
                        ) * ROW_TOLERANCE_FACTOR
                );

                double distance =
                        Math.abs(
                                wordCenter - center
                        );

                if (distance <= tolerance
                        && (distance < bestDistance || (distance == bestDistance
                        && bestGroup != null && group.sequence < bestGroup.sequence))) {

                    bestDistance = distance;

                    bestGroup = group;
                }
            }

            }

            if (bestGroup == null) {

                bestGroup =
                        new RowAccumulator();

                bestGroup.sequence = groups.size();
                groups.add(bestGroup);
            } else {
                double oldCenter = bestGroup.center();
                var bucket = byCenter.get(oldCenter);
                bucket.remove(bestGroup);
                if (bucket.isEmpty()) byCenter.remove(oldCenter);
            }

            bestGroup.add(word);
            byCenter.computeIfAbsent(bestGroup.center(), k -> new LinkedHashSet<>()).add(bestGroup);
        }

        // ======================================
        // CONVERT GROUPS INTO LAYOUT ROWS
        // ======================================

        List<LayoutRow> rows =
                new ArrayList<>();

        for (var group : groups) {

            rows.add(
                    group.toLayoutRow()
            );
        }

        // Preserve original top-to-bottom order.

        rows.sort(
                Comparator.comparingInt(
                        LayoutRow::top
                )
        );

        // ======================================
        // WORD PRESERVATION VALIDATION
        // ======================================

        int reconstructedWordCount =
                rows.stream()
                        .mapToInt(
                                row -> row.words().size()
                        )
                        .sum();

        if (reconstructedWordCount != sorted.size()) {

            throw new IllegalStateException(
                    "Spatial reconstruction failed: "
                    + "recognized word count mismatch"
            );
        }

        log.debug(
                "Spatial reconstruction completed: "
                + "inputWords={}, usableWords={}, "
                + "ignoredBlankWords={}, "
                + "reconstructedWords={}, rows={}",
                words.size(),
                sorted.size(),
                invalidWords,
                reconstructedWordCount,
                rows.size()
        );

        return rows;
    }

    // ==========================================
    // GENERATE SPATIAL TEXT
    // EXISTING PUBLIC METHOD PRESERVED
    // ==========================================

    public String reconstructText(
            List<DocumentExtractionService.OcrWord> words
    ) {

        List<LayoutRow> rows =
                reconstructRows(words);

        StringBuilder output =
                new StringBuilder();

        for (LayoutRow row : rows) {

            if (row.words().isEmpty()) {
                continue;
            }

            String rowText =
                    renderRow(row);

            if (!rowText.isBlank()) {

                output.append(rowText)
                        .append("\n");
            }
        }

        return output.toString().strip();
    }

    // ==========================================
    // RENDER INDIVIDUAL VISUAL ROW
    // NEW REUSABLE PUBLIC METHOD
    // ==========================================

    public String renderRow(LayoutRow row) {

        if (row == null
                || row.words().isEmpty()) {

            return "";
        }

        var rowWords =
                row.words();

        double characterWidth =
                estimateCharacterWidth(rowWords);

        StringBuilder output =
                new StringBuilder();

        int previousRight = -1;

        boolean firstWord = true;

        for (var word : rowWords) {

            if (word == null
                    || word.text() == null
                    || word.text().isBlank()) {

                continue;
            }

            if (!firstWord) {

                long gap = (long) word.left() - previousRight;

                // Preserve original column
                // separation behaviour.

                if (gap >
                        characterWidth * COLUMN_GAP_FACTOR) {

                    output.append(" | ");

                } else {

                    output.append(" ");
                }
            }

            output.append(word.text());

            int currentRight =
                    safeRight(word.left(), Math.max(1, word.width()));

            if (firstWord) {

                previousRight = currentRight;

            } else {

                // Preserve the furthest right boundary
                // when recognized words overlap.

                previousRight = Math.max(
                        previousRight,
                        currentRight
                );
            }

            firstWord = false;
        }

        return output.toString().strip();
    }

    // ==========================================
    // ESTIMATE AVERAGE CHARACTER WIDTH
    // COMPATIBLE WITH TABLE RECONSTRUCTION
    // ==========================================

    public double estimateCharacterWidth(
            List<DocumentExtractionService.OcrWord> words
    ) {

        if (words == null || words.isEmpty()) {

            return DEFAULT_CHARACTER_WIDTH;
        }

        double[] widths = words.stream()
                .filter(word -> word != null && word.text() != null
                        && !word.text().isBlank() && word.width() > 0)
                .mapToDouble(word -> (double) word.width() / Math.max(1,
                        word.text().codePointCount(0, word.text().length())))
                .filter(width -> Double.isFinite(width) && width > 0)
                .sorted().toArray();
        if (widths.length == 0) return DEFAULT_CHARACTER_WIDTH;
        int mid = widths.length / 2;
        return widths.length % 2 == 0
                ? (widths[mid - 1] + widths[mid]) / 2.0 : widths[mid];
    }

    // ==========================================
    // WORD POSITION HELPER
    // ==========================================

    private static int safeRight(int start, int size) {
        return (int) Math.min(Integer.MAX_VALUE, (long) start + size);
    }

    private static double verticalCenter(
            DocumentExtractionService.OcrWord word
    ) {

        return word.top()
                + Math.max(1, word.height()) / 2.0;
    }
}