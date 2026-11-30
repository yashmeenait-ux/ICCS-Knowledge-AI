package com.iccs.knowledge_ai.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

@Service
public class TableReconstructionService {

    private final SpatialLayoutService spatialLayoutService;

    @Value("${knowledge.ocr.minimum-confidence:80}")
    private double defaultMinimumConfidence;

    public TableReconstructionService(
            SpatialLayoutService spatialLayoutService
    ) {
        this.spatialLayoutService = spatialLayoutService;
    }

    // ==========================================
    // DATA STRUCTURES
    // ==========================================

    public record TableColumn(
            int index,
            String name,
            double left,
            double right
    ) {}

    public record TableCell(
            int columnIndex,
            String columnName,
            String value,
            double confidence,
            boolean missing,
            boolean requiresReview
    ) {}

    public record TableRow(
            int rowIndex,
            int top,
            int bottom,
            List<TableCell> cells,
            boolean requiresReview
    ) {}

    public record ReconstructedTable(
            String title,
            List<TableColumn> columns,
            List<TableRow> rows,
            double averageConfidence,
            boolean requiresReview
    ) {}

    private record WordGroup(
            String text,
            int left,
            int right
    ) {}

    // ==========================================
    // DEFAULT RECONSTRUCTION METHOD
    // ==========================================

    public List<ReconstructedTable> reconstructTables(
            List<DocumentExtractionService.OcrWord> words
    ) {

        return reconstructTables(
                words,
                defaultMinimumConfidence
        );
    }

    // ==========================================
    // MAIN TABLE RECONSTRUCTION
    // BACKWARD COMPATIBLE
    // ==========================================

    public List<ReconstructedTable> reconstructTables(
            List<DocumentExtractionService.OcrWord> words,
            double minimumConfidence
    ) {

        if (words == null || words.isEmpty()) {
            return List.of();
        }

        words = words.stream().filter(Objects::nonNull)
                .filter(w -> w.text() != null && !w.text().isBlank()
                        && w.width() > 0).toList();
        if (words.isEmpty()) return List.of();
        List<SpatialLayoutService.LayoutRow> layoutRows =
                spatialLayoutService.reconstructRows(words);

        if (layoutRows.isEmpty()) {
            return List.of();
        }

        List<ReconstructedTable> tables =
                new ArrayList<>();

        double pageLeft = words.stream()
                .mapToInt(
                        DocumentExtractionService
                                .OcrWord::left
                )
                .min()
                .orElse(0);

        double pageRight = words.stream()
                .mapToInt(
                        word -> word.left() + word.width()
                )
                .max()
                .orElse(0);

        List<List<WordGroup>> groupedRows = layoutRows.stream()
                .map(row -> groupWords(row.words())).toList();
        int index = 0;

        while (index < layoutRows.size()) {

            var headerRow = layoutRows.get(index);

            List<WordGroup> headerGroups =
                    groupedRows.get(index);

            if (!isPotentialHeader(headerGroups)) {

                index++;
                continue;
            }

            List<TableColumn> columns =
                    detectColumns(
                            headerGroups,
                            pageLeft,
                            pageRight
                    );

            if (columns.size() < 2) {

                index++;
                continue;
            }

            List<TableRow> bodyRows =
                    new ArrayList<>();

            int next = index + 1;

            while (next < layoutRows.size()) {

                var candidate = layoutRows.get(next);

                var candidateGroups =
                        groupedRows.get(next);

                // Stop at a probable new table header.

                if (!bodyRows.isEmpty()
                        && candidateGroups.stream().map(g -> g.text().strip().toLowerCase(Locale.ROOT)).toList()
                        .equals(columns.stream().map(c -> c.name().strip().toLowerCase(Locale.ROOT)).toList())) {

                    break;
                }

                // Stop at a substantial vertical gap.

                var previousRow =
                        layoutRows.get(next - 1);

                int verticalGap =
                        candidate.top()
                        - previousRow.bottom();

                int previousHeight = Math.max(
                        1,
                        previousRow.bottom()
                        - previousRow.top()
                );

                if (verticalGap > previousHeight * 3.5) {
                    break;
                }

                // Reconstruct the candidate row.

                TableRow tableRow =
                        reconstructRow(
                                bodyRows.size() + 1,
                                candidate,
                                columns,
                                minimumConfidence
                        );

                long populatedCells =
                        tableRow.cells()
                                .stream()
                                .filter(cell ->
                                        !cell.missing()
                                )
                                .count();

                if (populatedCells == 0) {
                    break;
                }

                // A long single-column paragraph is
                // likely outside the table.

                if (populatedCells == 1
                        && candidateGroups.size() == 1
                        && joinWords(candidate.words())
                                .length() > 80) {

                    break;
                }

                // Preserve incomplete rows for review.

                bodyRows.add(tableRow);

                next++;
            }

            long multiColumnRows =
                    bodyRows.stream()
                            .filter(row ->
                                    row.cells()
                                            .stream()
                                            .filter(cell ->
                                                    !cell.missing()
                                            )
                                            .count() >= 2
                            )
                            .count();

            // Require repeated multi-column evidence
            // before accepting a candidate table.

            // Require repeated independently separated groups, not merely words
            // crossing inferred column boundaries in ordinary prose.
            long alignedRows = 0;
            for (int k = index + 1; k < next; k++) {
                if (hasAlignedGroups(groupedRows.get(k), columns)) alignedRows++;
            }
            if (multiColumnRows >= 2 && alignedRows >= 2
                    && alignedRows * 2 >= bodyRows.size()) {

                String title =
                        detectTableTitle(
                                layoutRows,
                                index,
                                tables.size() + 1
                        );

                addTable(
                        tables,
                        title,
                        columns,
                        bodyRows
                );

                index = next;

            } else {

                index++;
            }
        }

        return List.copyOf(tables);
    }

    // ==========================================
    // GROUP WORDS INTO POSSIBLE CELLS
    // ==========================================

    private List<WordGroup> groupWords(
            List<DocumentExtractionService.OcrWord> words
    ) {

        if (words == null || words.isEmpty()) {
            return List.of();
        }

        var sorted = words.stream()
                .filter(word ->
                        word != null
                        && word.text() != null
                        && !word.text().isBlank()
                )
                .sorted(
                        Comparator.comparingInt(
                                DocumentExtractionService
                                        .OcrWord::left
                        )
                )
                .toList();

        if (sorted.isEmpty()) {
            return List.of();
        }

        double characterWidth =
                spatialLayoutService
                        .estimateCharacterWidth(sorted);

        double gapThreshold =
                Math.max(
                        4.0,
                        characterWidth * 3.5
                );

        List<WordGroup> groups =
                new ArrayList<>();

        StringBuilder currentText =
                new StringBuilder();

        int currentLeft =
                sorted.getFirst().left();

        int currentRight = currentLeft;

        for (var word : sorted) {

            int gap =
                    word.left() - currentRight;

            if (!currentText.isEmpty()
                    && gap > gapThreshold) {

                groups.add(
                        new WordGroup(
                                currentText.toString().strip(),
                                currentLeft,
                                currentRight
                        )
                );

                currentText.setLength(0);

                currentLeft = word.left();
                currentRight = word.left();
            }

            if (!currentText.isEmpty()) {
                currentText.append(" ");
            }

            currentText.append(word.text());

            currentRight = Math.max(
                    currentRight,
                    word.left() + word.width()
            );
        }

        if (!currentText.isEmpty()) {

            groups.add(
                    new WordGroup(
                            currentText.toString().strip(),
                            currentLeft,
                            currentRight
                    )
            );
        }

        return List.copyOf(groups);
    }

    // ==========================================
    // GENERIC HEADER DETECTION
    // ==========================================

    private boolean isPotentialHeader(
            List<WordGroup> groups
    ) {

        if (groups.size() < 2
                || groups.size() > 30) {

            return false;
        }

        long textualGroups =
                groups.stream()
                        .filter(group ->
                                group.text()
                                        .codePoints()
                                        .anyMatch(
                                                Character::isLetter
                                        )
                        )
                        .count();

        long numericGroups =
                groups.stream()
                        .filter(group ->
                                group.text()
                                        .codePoints()
                                        .anyMatch(Character::isDigit)
                                && group.text().codePoints().noneMatch(Character::isLetter)
                        )
                        .count();

        double textualRatio =
                (double) textualGroups
                / groups.size();

        double numericRatio =
                (double) numericGroups
                / groups.size();

        double uniqueRatio =
                (double) groups.stream()
                        .map(group ->
                                group.text()
                                        .strip()
                                        .toLowerCase(Locale.ROOT)
                        )
                        .distinct()
                        .count()
                / groups.size();

        double averageLength =
                groups.stream()
                        .mapToInt(
                                group -> group.text().length()
                        )
                        .average()
                        .orElse(0);

        return textualRatio >= 0.67
                && numericRatio <= 0.34
                && uniqueRatio >= 0.80
                && averageLength <= 40;
    }

    /** Independent gap-separated groups must fit distinct inferred columns. */
    private boolean hasAlignedGroups(List<WordGroup> groups, List<TableColumn> columns) {
        java.util.Set<Integer> matched = new java.util.HashSet<>();
        for (WordGroup group : groups) {
            double width = Math.max(1, group.right() - group.left());
            for (TableColumn column : columns) {
                double overlap = Math.max(0, Math.min(group.right(), column.right())
                        - Math.max(group.left(), column.left()));
                if (overlap / width >= 0.85) {
                    matched.add(column.index());
                    break;
                }
            }
        }
        return matched.size() >= 2;
    }

    // ==========================================
    // COLUMN BOUNDARY DETECTION
    // ==========================================

    private List<TableColumn> detectColumns(
            List<WordGroup> groups,
            double pageLeft,
            double pageRight
    ) {

        List<TableColumn> columns =
                new ArrayList<>();

        for (int i = 0; i < groups.size(); i++) {

            WordGroup current = groups.get(i);

            double leftBoundary;
            double rightBoundary;

            if (i == 0) {

                leftBoundary = pageLeft;

            } else {

                WordGroup previous =
                        groups.get(i - 1);

                leftBoundary =
                        (
                                previous.right()
                                + current.left()
                        ) / 2.0;
            }

            if (i == groups.size() - 1) {

                rightBoundary = pageRight;

            } else {

                WordGroup next =
                        groups.get(i + 1);

                rightBoundary =
                        (
                                current.right()
                                + next.left()
                        ) / 2.0;
            }

            if (rightBoundary <= leftBoundary) {
                return List.of();
            }

            columns.add(
                    new TableColumn(
                            i,
                            current.text(),
                            leftBoundary,
                            rightBoundary
                    )
            );
        }

        return List.copyOf(columns);
    }

    // ==========================================
    // RECONSTRUCT INDIVIDUAL TABLE ROW
    // ==========================================

    private TableRow reconstructRow(
            int rowIndex,
            SpatialLayoutService.LayoutRow layoutRow,
            List<TableColumn> columns,
            double minimumConfidence
    ) {

        List<List<DocumentExtractionService.OcrWord>>
                assignedWords = new ArrayList<>();

        boolean[] ambiguousCells =
                new boolean[columns.size()];

        for (int i = 0; i < columns.size(); i++) {

            assignedWords.add(new ArrayList<>());
        }

        for (var word : layoutRow.words()) {

            int bestColumn = -1;

            double bestOverlap = 0;
            double secondBestOverlap = 0;

            double wordLeft = word.left();

            double wordRight =
                    word.left() + word.width();

            for (int i = 0; i < columns.size(); i++) {

                TableColumn column =
                        columns.get(i);

                double overlap =
                        Math.max(
                                0,
                                Math.min(
                                        wordRight,
                                        column.right()
                                )
                                - Math.max(
                                        wordLeft,
                                        column.left()
                                )
                        );

                if (overlap > bestOverlap) {

                    secondBestOverlap = bestOverlap;
                    bestOverlap = overlap;
                    bestColumn = i;

                } else if (
                        overlap > secondBestOverlap
                ) {

                    secondBestOverlap = overlap;
                }
            }

            if (bestColumn >= 0) {

                assignedWords
                        .get(bestColumn)
                        .add(word);

                double coverage =
                        bestOverlap
                        / Math.max(1, word.width());

                if (coverage < 0.80
                        || (
                                secondBestOverlap > 0
                                && secondBestOverlap
                                        >= bestOverlap * 0.35
                        )) {

                    ambiguousCells[bestColumn] = true;
                }

            } else {

                // Never silently discard a recognized word.

                int nearestColumn =
                        findNearestColumn(
                                word,
                                columns
                        );

                assignedWords
                        .get(nearestColumn)
                        .add(word);

                ambiguousCells[nearestColumn] = true;
            }
        }

        List<TableCell> cells =
                new ArrayList<>();

        boolean rowRequiresReview = false;

        for (int i = 0; i < columns.size(); i++) {

            TableColumn column =
                    columns.get(i);

            var cellWords =
                    assignedWords.get(i);

            cellWords.sort(
                    Comparator.comparingInt(
                            DocumentExtractionService
                                    .OcrWord::left
                    )
            );

            String value =
                    joinWords(cellWords);

            boolean missing =
                    value.isBlank();

            double confidence =
                    cellWords.stream()
                            .mapToDouble(
                                    DocumentExtractionService
                                            .OcrWord::confidence
                            )
                            .average()
                            .orElse(0);

            boolean lowConfidenceWord =
                    cellWords.stream()
                            .anyMatch(word ->
                                    !Double.isFinite(
                                            word.confidence()
                                    )
                                    || word.confidence()
                                            < minimumConfidence
                            );

            boolean requiresReview =
                    missing
                    || ambiguousCells[i]
                    || lowConfidenceWord
                    || !Double.isFinite(confidence)
                    || confidence < minimumConfidence;

            if (requiresReview) {
                rowRequiresReview = true;
            }

            cells.add(
                    new TableCell(
                            column.index(),
                            column.name(),
                            value,
                            confidence,
                            missing,
                            requiresReview
                    )
            );
        }

        return new TableRow(
                rowIndex,
                layoutRow.top(),
                layoutRow.bottom(),
                List.copyOf(cells),
                rowRequiresReview
        );
    }

    // ==========================================
    // NEAREST COLUMN FALLBACK
    // ==========================================

    private int findNearestColumn(
            DocumentExtractionService.OcrWord word,
            List<TableColumn> columns
    ) {

        double wordCenter =
                word.left() + word.width() / 2.0;

        int bestIndex = 0;

        double bestDistance =
                Double.MAX_VALUE;

        for (int i = 0; i < columns.size(); i++) {

            TableColumn column =
                    columns.get(i);

            double distance;

            if (wordCenter < column.left()) {

                distance =
                        column.left() - wordCenter;

            } else if (
                    wordCenter > column.right()
            ) {

                distance =
                        wordCenter - column.right();

            } else {

                distance = 0;
            }

            if (distance < bestDistance) {

                bestDistance = distance;
                bestIndex = i;
            }
        }

        return bestIndex;
    }

    // ==========================================
    // POSSIBLE TABLE TITLE
    // ==========================================

    private String detectTableTitle(
            List<SpatialLayoutService.LayoutRow> rows,
            int headerIndex,
            int tableNumber
    ) {

        if (headerIndex <= 0) {

            return "Table " + tableNumber;
        }

        var previousRow =
                rows.get(headerIndex - 1);

        var headerRow =
                rows.get(headerIndex);

        int gap =
                headerRow.top()
                - previousRow.bottom();

        int height = Math.max(
                1,
                previousRow.bottom()
                - previousRow.top()
        );

        String candidate =
                joinWords(previousRow.words());

        if (candidate.isBlank()
                || candidate.endsWith(".")
                || candidate.split("\\s+").length > 12
                || candidate.length() > 120
                || gap > height * 3.5
                || groupWords(previousRow.words())
                        .size() != 1) {

            return "Table " + tableNumber;
        }

        return candidate;
    }

    // ==========================================
    // FINALIZE TABLE
    // ==========================================

    private void addTable(
            List<ReconstructedTable> tables,
            String title,
            List<TableColumn> columns,
            List<TableRow> rows
    ) {

        if (columns.isEmpty()
                || rows.isEmpty()) {

            return;
        }

        double averageConfidence =
                rows.stream()
                        .flatMap(
                                row -> row.cells().stream()
                        )
                        .filter(cell ->
                                !cell.missing()
                                && Double.isFinite(
                                        cell.confidence()
                                )
                        )
                        .mapToDouble(
                                TableCell::confidence
                        )
                        .average()
                        .orElse(0);

        // Heuristic table reconstruction cannot
        // independently establish source accuracy.
        // Keep all candidate tables subject to review.

        tables.add(
                new ReconstructedTable(
                        title,
                        List.copyOf(columns),
                        List.copyOf(rows),
                        averageConfidence,
                        true
                )
        );
    }

    // ==========================================
    // GENERATE STRUCTURED TABLE PREVIEW
    // ==========================================

    public String generatePreview(
            List<ReconstructedTable> tables
    ) {

        if (tables == null || tables.isEmpty()) {

            return "No potential tables detected.";
        }

        StringBuilder output =
                new StringBuilder();

        int tableNumber = 1;

        for (var table : tables) {

            output.append("\n[Table: ")
                    .append(tableNumber++)
                    .append("]\n");

            output.append("[Section: ")
                    .append(table.title())
                    .append("]\n");

            output.append("[Table columns: ");

            output.append(
                    String.join(
                            " | ",
                            table.columns()
                                    .stream()
                                    .map(TableColumn::name)
                                    .toList()
                    )
            );

            output.append("]\n");

            output.append("Average confidence: ")
                    .append(
                            String.format(
                                    Locale.ROOT,
                                    "%.2f",
                                    table.averageConfidence()
                            )
                    )
                    .append("%\n");

            for (var row : table.rows()) {

                List<String> values =
                        new ArrayList<>();

                for (var cell : row.cells()) {

                    String value;

                    if (cell.missing()) {

                        value = "[MISSING]"; // Unknown: may be blank, merged or unrecognized.

                    } else {

                        value = cell.value()
                                .replace("|", "\\|");

                        if (cell.requiresReview()) {

                            value += " [REVIEW]";
                        }
                    }

                    values.add(value);
                }

                output.append(
                        String.join(" | ", values)
                );

                if (row.requiresReview()) {

                    output.append(" [REVIEW]");
                }

                output.append("\n");
            }

            output.append(
                    "[REVIEW] Table requires verification\n"
            );

            output.append("\n");
        }

        return output.toString().strip();
    }

    // ==========================================
    // WORD JOINING
    // ==========================================

    private String joinWords(
            List<DocumentExtractionService.OcrWord> words
    ) {

        StringBuilder result =
                new StringBuilder();

        for (var word : words) {
            if (word == null || word.text() == null || word.text().isBlank()) continue;

            if (!result.isEmpty()) {

                result.append(" ");
            }

            result.append(word.text());
        }

        return result.toString().strip();
    }
}