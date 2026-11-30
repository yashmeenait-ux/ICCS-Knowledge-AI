package com.iccs.knowledge_ai.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ContextAwareChunkingService {

    private static final Logger log =
            LoggerFactory.getLogger(
                    ContextAwareChunkingService.class
            );

    // ==========================================
    // CONFIGURATION
    // ==========================================

    @Value("${knowledge.chunk-size:800}")
    private int chunkSize;

    @Value("${knowledge.chunk-overlap:150}")
    private int chunkOverlap;

    @Value("${knowledge.chunk-context-enabled:"
            + "${knowledge.chunking.context-enabled:true}}")
    private boolean contextEnabled;

    @Value("${knowledge.chunk-max-context-length:500}")
    private int maxContextLength;

    @Value("${knowledge.chunk-table-overlap-enabled:false}")
    private boolean tableOverlapEnabled;

    // ==========================================
    // HEADING AND TABLE PATTERNS
    // ==========================================

    private static final Pattern NUMBERED_HEADING =
            Pattern.compile(
                    "^\\d+(?:\\.\\d+)*[.)]\\s+"
                    + "[\\p{L}][\\p{L} /&()'.,-]{2,70}:?$"
            );

    private static final Pattern EXPLICIT_SECTION =
            Pattern.compile(
                    "^\\[Section:\\s*(.+)]$",
                    Pattern.CASE_INSENSITIVE
            );

    private static final Pattern EXPLICIT_TABLE_HEADER =
            Pattern.compile(
                    "^\\[Table columns:\\s*(.+)]$",
                    Pattern.CASE_INSENSITIVE
            );

    private static final Pattern EXPLICIT_TABLE =
            Pattern.compile(
                    "^\\[Table:\\s*(.+)]$",
                    Pattern.CASE_INSENSITIVE
            );

    private static final Pattern DATE_PATTERN =
            Pattern.compile(
                    "(?i)(?:"
                    + "\\b\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{2,4}\\b"
                    + "|\\b\\d{1,2}\\s+"
                    + "(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?"
                    + "|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?"
                    + "|Aug(?:ust)?|Sep(?:tember)?"
                    + "|Oct(?:ober)?|Nov(?:ember)?"
                    + "|Dec(?:ember)?)\\b"
                    + ")"
            );

    private static final Pattern GRADE_PATTERN =
            Pattern.compile(
                    "(?i)\\b[A-Z]{1,3}[- ]?\\d{1,2}\\b"
            );

    private static final Pattern PAGE_NUMBER =
            Pattern.compile(
                    "(?i)^page\\s+\\d+"
                    + "(?:\\s+of\\s+\\d+)?$"
            );

    private static final Pattern EMPTY_FORM =
            Pattern.compile("^[_\\s.]{5,}$");

    private static final Pattern COLUMN_GAP =
            Pattern.compile("\\t+| {3,}");

    // ==========================================
    // EXISTING PUBLIC DATA STRUCTURE
    // ==========================================

    public record KnowledgeChunk(
            int pageNumber,
            String section,
            String content
    ) {}

    // ==========================================
    // INTERNAL CONTENT UNIT
    // ==========================================

    private record ContentUnit(
            long id,
            String text,
            boolean tableRow,
            boolean metadata,
            boolean contextOnly
    ) {}

    // ==========================================
    // INTERNAL DOCUMENT CONTEXT
    // ==========================================

    private static final class ChunkContext {

        private String section = "";

        private String tableHeader = "";

        private String tableTitle = "";

        private final List<String> conditions =
                new ArrayList<>();

        private void startSection(String newSection) {

            section = newSection;

            tableHeader = "";

            tableTitle = "";

            conditions.clear();
        }

        private void startTable(String newTable) {

            tableTitle = newTable;

            tableHeader = "";
        }

        private void addCondition(String condition) {

            if (!conditions.contains(condition)) {

                conditions.add(condition);
            }
        }
    }

    // ==========================================
    // MAIN CHUNK GENERATION
    // ==========================================

    public List<KnowledgeChunk> generateChunks(
            String documentTitle,
            List<DocumentExtractionService.ExtractedPage> pages
    ) {

        if (pages == null || pages.isEmpty()) {

            return List.of();
        }

        validateConfiguration();

        String title = documentTitle == null
                ? ""
                : documentTitle.strip();

        List<KnowledgeChunk> chunks =
                new ArrayList<>();

        List<Long> expectedUnits =
                new ArrayList<>();

        List<Long> emittedUnits =
                new ArrayList<>();

        // Context survives page boundaries.

        ChunkContext context =
                new ChunkContext();

        long nextUnitId = 0;

        int originalLines = 0;

        int tableRows = 0;

        int detectedSections = 0;

        int detectedTables = 0;

        int emptyPages = 0;

        int metadataLines = 0;

        int oversizedRows = 0;

        for (var page : pages) {

            if (page == null
                    || page.text() == null
                    || page.text().isBlank()) {

                emptyPages++;

                continue;
            }

            List<ContentUnit> buffer =
                    new ArrayList<>();

            String normalizedText =
                    page.text()
                            .replace("\r\n", "\n")
                            .replace('\r', '\n')
                            .replace('\u00A0', ' ');

            String[] lines =
                    normalizedText.split("\n", -1);

            // Pages with extracted physical tables carry explicit markers; do not
            // guess further table headers from ordinary lines on those pages.
            boolean structuredPage =
                    normalizedText.contains("[Table columns:");

            for (String raw : lines) {

                String line = raw.strip();

                if (line.isBlank()) {

                    continue;
                }

                originalLines++;

                // ==================================
                // EXPLICIT SECTION DETECTION
                // ==================================

                Matcher sectionMatcher =
                        EXPLICIT_SECTION.matcher(line);

                boolean explicitSection =
                        sectionMatcher.matches();

                boolean heading =
                        contextEnabled
                        && (
                                explicitSection
                                || isHeading(line)
                        );

                if (heading) {

                    String newSection =
                            explicitSection
                                    ? sectionMatcher.group(1).strip()
                                    : line;

                    if (!newSection.equalsIgnoreCase(
                            context.section
                    )) {

                        // Save the previous section
                        // BEFORE changing its context.

                        emit(
                                chunks,
                                title,
                                page.pageNumber(),
                                context,
                                buffer,
                                emittedUnits
                        );

                        buffer.clear();

                        context.startSection(
                                newSection
                        );

                        detectedSections++;
                    }
                }

                // ==================================
                // EXPLICIT TABLE DETECTION
                // ==================================

                Matcher tableMatcher =
                        EXPLICIT_TABLE.matcher(line);

                if (contextEnabled
                        && tableMatcher.matches()) {

                    if (hasBody(buffer)) {
emit(
                            chunks,
                            title,
                            page.pageNumber(),
                            context,
                            buffer,
                            emittedUnits
                    );

                    buffer.clear();
                        }

                    context.startTable(
                            tableMatcher.group(1).strip()
                    );

                    detectedTables++;
                }

                // ==================================
                // TABLE HEADER DETECTION
                // ==================================

                boolean tableHeader =
                        isExplicitTableHeader(line)
                        || (!structuredPage
                                && isNativeTableHeader(line));

                if (contextEnabled && tableHeader) {

                    String newHeader =
                            normalizeTableHeader(line);

                    if (!newHeader.equalsIgnoreCase(
                            context.tableHeader
                    )) {

                        // Prevent the new table header
                        // from affecting earlier content.

                        if (hasBody(buffer)) {
emit(
                                chunks,
                                title,
                                page.pageNumber(),
                                context,
                                buffer,
                                emittedUnits
                        );

                        buffer.clear();
                        }

                        context.tableHeader =
                                newHeader;

                        detectedTables++;
                    }
                }

                // ==================================
                // CONTEXTUAL CONDITIONS
                // ==================================

                if (contextEnabled
                        && isContextCondition(line)) {

                    // Keep earlier chunks associated
                    // with their earlier conditions.

                    if (!context.conditions.contains(line)) {

                        if (hasBody(buffer)) {
emit(
                                chunks,
                                title,
                                page.pageNumber(),
                                context,
                                buffer,
                                emittedUnits
                        );

                        buffer.clear();
                        }

                        context.addCondition(line);
                    }
                }

                // ==================================
                // CLASSIFY CONTENT
                // ==================================

                boolean tableMarker = tableMatcher.matches();
                boolean condition = contextEnabled && isContextCondition(line);
                boolean contextOnly = heading || tableMarker || tableHeader || condition;
                boolean tableRow = !heading && !tableMarker && !condition
                        && !tableHeader && (structuredPage
                        ? line.contains("|")
                        : isTableRow(line));

                // A clear prose sentence after a structured table ends its context.
                // Single-cell rows are ambiguous: do not infer an end from short text.
                if (contextEnabled && structuredPage && !contextOnly && !tableRow
                        && !context.tableHeader.isBlank() && line.length() >= 80
                        && line.matches(".*[.!?]$")) {
                    emit(chunks, title, page.pageNumber(), context, buffer, emittedUnits);
                    buffer.clear();
                    context.tableHeader = "";
                    context.tableTitle = "";
                }

                boolean metadata =
                        isMetadata(line);

                if (tableRow) {

                    tableRows++;
                }

                if (metadata) {

                    metadataLines++;
                }

                if (tableRow
                        && line.length() > chunkSize) {

                    oversizedRows++;
                }

                // ==================================
                // PRESERVE ALL NON-BLANK CONTENT
                // ==================================

                List<String> units =
                        splitLine(
                                line,
                                tableRow || contextOnly
                        );

                for (String unit : units) {

                    ContentUnit contentUnit =
                            new ContentUnit(
                                    nextUnitId++,
                                    unit,
                                    tableRow,
                                    metadata,
                                    contextOnly
                            );

                    expectedUnits.add(
                            contentUnit.id()
                    );

                    int projectedLength =
                            length(buffer)
                            + unit.length()
                            + 1;

                    if (!buffer.isEmpty()
                            && hasBody(buffer)
                            && projectedLength > chunkSize
                            && !canKeepContinuation(buffer, contentUnit, projectedLength)) {

                        emit(
                                chunks,
                                title,
                                page.pageNumber(),
                                context,
                                buffer,
                                emittedUnits
                        );

                        List<ContentUnit> overlap =
                                calculateOverlap(
                                        buffer,
                                        tableRow
                                );

                        buffer.clear();

                        if (length(overlap)
                                + unit.length()
                                + 1 <= chunkSize) {

                            buffer.addAll(overlap);
                        }
                    }

                    buffer.add(contentUnit);
                }
            }

            // Flush each page independently.
            // Keep section and table context
            // available for the following page.

            emit(
                    chunks,
                    title,
                    page.pageNumber(),
                    context,
                    buffer,
                    emittedUnits
            );
        }

        // ======================================
        // CONTENT PRESERVATION VALIDATION
        // ======================================

        validatePreservation(
                expectedUnits,
                emittedUnits
        );

        log.info(
                "Context-aware chunking completed: "
                + "pages={}, emptyPages={}, chunks={}, "
                + "originalLines={}, tableRows={}, "
                + "sections={}, tableMarkers={}, "
                + "metadataLines={}, oversizedRows={}, "
                + "preservedUnits={}",
                pages.size(),
                emptyPages,
                chunks.size(),
                originalLines,
                tableRows,
                detectedSections,
                detectedTables,
                metadataLines,
                oversizedRows,
                expectedUnits.size()
        );

        if (oversizedRows > 0) {

            log.warn(
                    "{} table rows exceed the configured "
                    + "chunk size and were preserved intact",
                    oversizedRows
            );
        }

        return List.copyOf(chunks);
    }

    // ==========================================
    // CONFIGURATION VALIDATION
    // ==========================================

    private void validateConfiguration() {

        if (chunkSize < 200
                || chunkOverlap < 0
                || chunkOverlap >= chunkSize
                || maxContextLength < 0) {

            throw new IllegalStateException(
                    "Invalid knowledge chunk configuration: "
                    + "size=" + chunkSize
                    + ", overlap=" + chunkOverlap
                    + ", maxContextLength="
                    + maxContextLength
            );
        }
    }

    // ==========================================
    // CONSERVATIVE HEADING DETECTION
    // ==========================================

    private boolean isHeading(String line) {

        // A numbered title such as "6. Compensatory Offs:" is a heading even when the
        // PDF spaces it widely; test it before the column-gap table check.
        if (line != null && !line.contains("|")
                && NUMBERED_HEADING.matcher(
                        line.strip().replaceAll("\\s+", " ")).matches()
                && !DATE_PATTERN.matcher(line).find()) {

            return true;
        }

        if (line == null
                || line.isBlank()
                || line.length() > 90
                || isTableRow(line)
                || isMetadata(line)
                || DATE_PATTERN.matcher(line).find()
                || GRADE_PATTERN.matcher(line).find()) {

            return false;
        }

        if (NUMBERED_HEADING.matcher(line).matches()) {

            return true;
        }

        // Detect short uppercase section headings,
        // but not sentences, grades or numeric rows.

        long letterCount =
                line.codePoints()
                        .filter(Character::isLetter)
                        .count();

        long digitCount =
                line.codePoints()
                        .filter(Character::isDigit)
                        .count();

        int wordCount =
                line.split("\\s+").length;

        return letterCount >= 5
                && digitCount == 0
                && wordCount >= 2
                && wordCount <= 10
                && !line.endsWith(".")
                && !line.contains(":")
                && line.equals(
                        line.toUpperCase(Locale.ROOT)
                );
    }

    // ==========================================
    // TABLE ROW DETECTION
    // ==========================================

    private boolean isTableRow(String line) {

        if (line == null || line.isBlank()) {

            return false;
        }

        if (line.contains("|")
                || line.contains("\t")
                || COLUMN_GAP.matcher(line).find()) {

            return true;
        }

        // Dates and grade references alone do not establish a table.
        return false;
    }

    // ==========================================
    // TABLE HEADER DETECTION
    // ==========================================

    private boolean isExplicitTableHeader(
            String line
    ) {

        return EXPLICIT_TABLE_HEADER
                .matcher(line)
                .matches();
    }

    private boolean isNativeTableHeader(
            String line
    ) {

        if (line.length() > 200
                || DATE_PATTERN.matcher(line).find()
                || GRADE_PATTERN.matcher(line).find()) {

            return false;
        }

        String[] columns;

        if (line.contains("|")) {

            columns = line.split("\\|");

        } else {

            columns = COLUMN_GAP.split(line);
        }

        List<String> validColumns =
                new ArrayList<>();

        for (String column : columns) {

            String value = column.strip();

            if (!value.isBlank()) {

                validColumns.add(value);
            }
        }

        if (validColumns.size() < 2
                || validColumns.size() > 20) {

            return false;
        }

        // Wrapped cell fragments are not headers: duplicates ("Sr. | Sr.") or
        // pieces that start lowercase ("dent | nt | sident").
        Set<String> seen = new HashSet<>();
        for (String column : validColumns) {
            if (!seen.add(column.toLowerCase(Locale.ROOT))
                    || Character.isLowerCase(column.codePointAt(0))) {
                return false;
            }
        }

        long textualColumns =
                validColumns.stream()
                        .filter(column ->
                                column.length() <= 40
                                && column.codePoints()
                                        .anyMatch(
                                                Character::isLetter
                                        )
                                && column.codePoints()
                                        .noneMatch(
                                                Character::isDigit
                                        )
                        )
                        .count();

        return textualColumns
                == validColumns.size();
    }

    private String normalizeTableHeader(
            String line
    ) {

        Matcher matcher =
                EXPLICIT_TABLE_HEADER.matcher(line);

        if (matcher.matches()) {

            return "[Table columns: "
                    + matcher.group(1).strip()
                    + "]";
        }

        return "[Table columns: "
                + COLUMN_GAP.matcher(line)
                        .replaceAll(" | ")
                + "]";
    }

    // ==========================================
    // POLICY CONDITION DETECTION
    // ==========================================

    private boolean isContextCondition(
            String line
    ) {

        if (line.length() > 300
                || isExplicitTableHeader(line)) {

            return false;
        }

        String lower =
                line.toLowerCase(Locale.ROOT);

        // Recognize explicitly labelled conditions.
        // Do not infer or invent policy values.

        return lower.matches(
                "^(?:applicable grades?"
                + "|applicable levels?"
                + "|applicable locations?"
                + "|applicable regions?"
                + "|applicability"
                + "|eligibility"
                + "|effective date"
                + "|grades?"
                + "|regions?"
                + "|locations?"
                + "|scope)"
                + "\\s*[:=-]\\s*.+$"
        );
    }

    // ==========================================
    // DOCUMENT METADATA DETECTION
    // ==========================================

    private boolean isMetadata(String line) {

        return PAGE_NUMBER.matcher(line).matches()
                || EMPTY_FORM.matcher(line).matches();
    }

    // ==========================================
    // SAFE LINE SPLITTING
    // ==========================================

    private List<String> splitLine(
            String line,
            boolean tableRow
    ) {

        // Never divide a table row into separate
        // chunks because its values are related.

        if (tableRow
                || line.length() <= chunkSize) {

            return List.of(line);
        }

        List<String> result =
                new ArrayList<>();

        int start = 0;

        while (start < line.length()) {

            int end = Math.min(
                    start + chunkSize,
                    line.length()
            );

            if (end < line.length()) {

                int boundary =
                        line.lastIndexOf(' ', end);

                if (boundary > start) {

                    end = boundary;
                }

                // Avoid splitting Unicode
                // surrogate pairs.

                if (end > start
                        && end < line.length()
                        && Character.isHighSurrogate(
                                line.charAt(end - 1)
                        )
                        && Character.isLowSurrogate(
                                line.charAt(end)
                        )) {

                    end--;
                }
            }

            if (end <= start) {

                end = Math.min(
                        start + chunkSize,
                        line.length()
                );
            }

            String part =
                    line.substring(start, end)
                            .strip();

            if (!part.isBlank()) {

                result.add(part);
            }

            start = end;

            while (start < line.length()
                    && Character.isWhitespace(
                            line.charAt(start)
                    )) {

                start++;
            }
        }

        return result;
    }

    // ==========================================
    // CONTROLLED CHUNK OVERLAP
    // ==========================================

    private List<ContentUnit> calculateOverlap(
            List<ContentUnit> buffer,
            boolean incomingTableRow
    ) {

        if (chunkOverlap == 0) {

            return List.of();
        }

        if (incomingTableRow
                && !tableOverlapEnabled) {

            return List.of();
        }

        List<ContentUnit> result =
                new ArrayList<>();

        int size = 0;

        for (int i = buffer.size() - 1;
             i >= 0;
             i--) {

            ContentUnit unit =
                    buffer.get(i);

            if (unit.metadata() || unit.contextOnly()) {

                break;
            }

            if (unit.tableRow()
                    && !tableOverlapEnabled) {

                break;
            }

            int unitLength =
                    unit.text().length() + 1;

            if (size + unitLength
                    > chunkOverlap) {

                break;
            }

            result.addFirst(unit);

            size += unitLength;
        }

        return result;
    }

    // ==========================================
    // BUFFER LENGTH
    // ==========================================

    private boolean hasBody(List<ContentUnit> units) {
        return units.stream().anyMatch(u -> !u.contextOnly() && !u.metadata());
    }

    private boolean canKeepContinuation(List<ContentUnit> buffer,
            ContentUnit incoming, int projectedLength) {
        if (incoming.tableRow() || incoming.contextOnly() || incoming.metadata()
                || projectedLength > (long) chunkSize * 3 / 2) return false;
        ContentUnit previous = buffer.getLast();
        return !previous.tableRow() && !previous.contextOnly() && !previous.metadata()
                && !previous.text().matches(".*[.!?;:]$");
    }

    private int length(
            List<ContentUnit> units
    ) {

        return units.stream()
                .mapToInt(
                        unit ->
                                unit.text().length() + 1
                )
                .sum();
    }

    // ==========================================
    // EMIT FINAL CHUNK
    // ==========================================

    private void emit(
            List<KnowledgeChunk> chunks,
            String title,
            int page,
            ChunkContext context,
            List<ContentUnit> buffer,
            List<Long> emittedUnits
    ) {

        if (buffer.isEmpty()) {

            return;
        }

        String body =
                String.join(
                        "\n",
                        buffer.stream()
                                .map(ContentUnit::text)
                                .toList()
                );

        StringBuilder content =
                new StringBuilder();

        content.append("[Page: ")
                .append(page)
                .append("]\n");

        if (!title.isBlank()) {

            content.append("[Document: ")
                    .append(title)
                    .append("]\n");
        }

        if (contextEnabled) {

            appendContext(
                    content,
                    context,
                    buffer
            );
        }

        content.append(body);

        chunks.add(
                new KnowledgeChunk(
                        page,
                        contextEnabled
                                ? context.section
                                : "",
                        content.toString()
                )
        );

        for (ContentUnit unit : buffer) {

            emittedUnits.add(unit.id());
        }
    }

    // ==========================================
    // ATTACH SECTION AND TABLE CONTEXT
    // ==========================================

    private void appendContext(
            StringBuilder content,
            ChunkContext context,
            List<ContentUnit> buffer
    ) {

        List<String> bodyLines =
                buffer.stream()
                        .map(ContentUnit::text)
                        .toList();

        StringBuilder prefix =
                new StringBuilder();

        if (!context.section.isBlank()) {

            String sectionMarker =
                    "[Section: "
                    + context.section
                    + "]";

            if (!bodyLines.contains(sectionMarker) && !bodyLines.contains(context.section)) {

                prefix.append(sectionMarker)
                        .append("\n");
            }
        }

        for (String condition :
                context.conditions) {

            if (!bodyLines.contains(condition)) {

                prefix.append("[Context: ")
                        .append(condition)
                        .append("]\n");
            }
        }

        boolean containsTableRows =
                buffer.stream()
                        .anyMatch(ContentUnit::tableRow);

        if (containsTableRows || (!context.tableHeader.isBlank() && hasBody(buffer))) {

            if (!context.tableTitle.isBlank()) {

                String tableMarker =
                        "[Table: "
                        + context.tableTitle
                        + "]";

                if (!bodyLines.contains(tableMarker)) {

                    prefix.append(tableMarker)
                            .append("\n");
                }
            }

            if (!context.tableHeader.isBlank()
                    && !bodyLines.contains(
                            context.tableHeader
                    )) {

                prefix.append(
                        context.tableHeader
                ).append("\n");
            }
        }

        // Do not truncate policy conditions or
        // table headers merely to meet a soft limit.

        if (prefix.length() > maxContextLength) {

            log.debug(
                    "Context length {} exceeds soft "
                    + "limit {}; preserving full context",
                    prefix.length(),
                    maxContextLength
            );
        }

        content.append(prefix);
    }

    // ==========================================
    // CONTENT PRESERVATION CHECK
    // ==========================================

    private void validatePreservation(
            List<Long> expectedUnits,
            List<Long> emittedUnits
    ) {

        // Overlap may repeat a unit, but every
        // original unit must be emitted in order.

        List<Long> uniqueEmitted =
                new ArrayList<>(
                        new java.util.LinkedHashSet<>(
                                emittedUnits
                        )
                );

        if (!expectedUnits.equals(uniqueEmitted)) {

            log.error(
                    "Chunk preservation failed: "
                    + "expectedUnits={}, emittedUnits={}",
                    expectedUnits.size(),
                    uniqueEmitted.size()
            );

            throw new IllegalStateException(
                    "Knowledge chunking failed "
                    + "content preservation validation"
            );
        }

        log.debug(
                "Chunk preservation validation passed: "
                + "uniqueUnits={}, overlapUnits={}",
                uniqueEmitted.size(),
                emittedUnits.size()
                        - uniqueEmitted.size()
        );
    }
}