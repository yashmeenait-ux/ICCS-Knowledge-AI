package com.iccs.knowledge_ai.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.cos.COSName;
import java.awt.geom.Point2D;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import java.util.Map;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;

import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;

import java.io.IOException;
import java.io.InputStream;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Service
public class DocumentExtractionService {

    private static final Logger log =
            LoggerFactory.getLogger(
                    DocumentExtractionService.class
            );

    // ==========================================
    // DEPENDENCY INJECTION
    // ==========================================

    private final SpatialLayoutService spatialLayoutService;

    private final TableReconstructionService tableReconstructionService;
    private final VectorTableExtractionService vectorTableService;

    public DocumentExtractionService(
            SpatialLayoutService spatialLayoutService,
            TableReconstructionService tableReconstructionService,
            VectorTableExtractionService vectorTableService
    ) {
        this.spatialLayoutService = spatialLayoutService;
        this.tableReconstructionService = tableReconstructionService;
        this.vectorTableService = vectorTableService;
    }

    // ==========================================
    // OCR CONFIGURATION
    // ==========================================

    @Value("${knowledge.ocr.enabled:true}")
    private boolean ocrEnabled;

    @Value("${knowledge.ocr.executable:tesseract}")
    private String executable;

    @Value("${knowledge.ocr.language:eng}")
    private String language;

    @Value("${knowledge.ocr.dpi:300}")
    private int dpi;

    @Value("${knowledge.ocr.timeout-seconds:180}")
    private long timeoutSeconds;

    @Value("${knowledge.ocr.minimum-text-length:50}")
    private int minimumTextLength;

    @Value("${knowledge.ocr.engine-mode:1}")
    private int engineMode;

    @Value("${knowledge.ocr.page-segmentation-mode:6}")
    private int segmentationMode;

    @Value("${knowledge.ocr.minimum-confidence:80}")
    private double minimumConfidence;

    @Value("${knowledge.ocr.preprocessing-enabled:true}")
    private boolean preprocessingEnabled;

    @Value("${knowledge.ocr.multi-pass-enabled:true}")
    private boolean multiPassEnabled;

    @Value("${knowledge.ocr.layout-enabled:true}")
    private boolean layoutEnabled;

    @Value("${knowledge.ocr.layout-preview-enabled:false}")
    private boolean layoutPreviewEnabled;

    @Value("${knowledge.ocr.table-enabled:true}")
    private boolean tableEnabled;

    @Value("${knowledge.ocr.table-preview-enabled:false}")
    private boolean tablePreviewEnabled;

    // ==========================================
    // DATA STRUCTURES
    // ==========================================

    public record ExtractedPage(
            int pageNumber,
            String text,
            String extractionMethod,
            String originalText,
            String tablePreview,
            List<String> issues
    ) {
        public ExtractedPage {
            issues = issues == null ? List.of() : List.copyOf(issues);
        }
        public ExtractedPage(int pageNumber, String text, String extractionMethod) {
            this(pageNumber, text, extractionMethod, text, "", List.of());
        }
    }

    public record OcrWord(
            String text,
            int left,
            int top,
            int width,
            int height,
            double confidence,
            int blockNumber,
            int paragraphNumber,
            int lineNumber
    ) {}

    public record OcrResult(
            String text,
            List<OcrWord> words,
            double averageConfidence,
            int segmentationMode,
            double qualityScore
    ) {}


    private static Map<String, Integer> tokens(String text) {
        Map<String, Integer> counts = new TreeMap<>();
        for (String token : text.replace("|", " ").strip().split("\\s+")) {
            if (!token.isBlank()) counts.merge(token, 1, Integer::sum);
        }
        return counts;
    }

    // PDFBox supplies positioned text runs. Keep the original text output
    // and use coordinates only for a separately validated layout candidate.
    private static final class PositionedStripper extends PDFTextStripper {
        private final List<OcrWord> words = new ArrayList<>();
        private int line = 1;
        private PositionedStripper() throws IOException { setSortByPosition(true); }
        @Override
        protected void writeLineSeparator() throws IOException {
            super.writeLineSeparator();
            line++;
        }
        @Override
        protected void writeString(String text, List<TextPosition> positions) throws IOException {
            super.writeString(text, positions);
            List<TextPosition> run = new ArrayList<>();
            for (TextPosition pos : positions) {
                if (pos.getUnicode() == null || pos.getUnicode().isBlank()) {
                    save(run); run.clear(); continue;
                }
                if (!run.isEmpty()) {
                    TextPosition prev = run.getLast();
                    float gap = pos.getXDirAdj() - prev.getXDirAdj() - prev.getWidthDirAdj();
                    if (gap > Math.max(1, prev.getWidthOfSpace()) * 0.5) {
                        save(run); run.clear();
                    }
                }
                run.add(pos);
            }
            save(run);
        }
        private void save(List<TextPosition> run) {
            if (run.isEmpty()) return;
            StringBuilder value = new StringBuilder();
            double l = Double.POSITIVE_INFINITY, r = Double.NEGATIVE_INFINITY;
            double t = Double.POSITIVE_INFINITY, b = Double.NEGATIVE_INFINITY;
            for (TextPosition p : run) {
                value.append(p.getUnicode());
                l = Math.min(l, p.getXDirAdj());
                r = Math.max(r, p.getXDirAdj() + p.getWidthDirAdj());
                t = Math.min(t, p.getYDirAdj() - p.getHeightDir());
                b = Math.max(b, p.getYDirAdj());
            }
            words.add(new OcrWord(value.toString(), Math.max(0,(int)Math.round(l*10)),
                    Math.max(0,(int)Math.round(t*10)), Math.max(1,(int)Math.round((r-l)*10)),
                    Math.max(1,(int)Math.round((b-t)*10)), 100.0, 0, 0, line));
        }
    }

    @Value("${knowledge.ocr.verify-image-backed-text:false}")
    private boolean verifyImageBackedText;

    @Value("${knowledge.ocr.adaptive-enabled:false}")
    private boolean adaptiveOcrEnabled;

    @Value("${knowledge.ocr.image-coverage-threshold:0.70}")
    private double imageCoverageThreshold;

    // Measure painted image coverage without decoding image pixels.
    private static final class ImageCoverage extends PDFGraphicsStreamEngine {
        private final Area images = new Area();
        private final Path2D path = new Path2D.Double();
        ImageCoverage(PDPage page) { super(page); }
        @Override public void drawImage(PDImage image) {
            var transform = getGraphicsState().getCurrentTransformationMatrix().createAffineTransform();
            images.add(new Area(transform.createTransformedShape(new Rectangle2D.Double(0, 0, 1, 1))));
        }
        @Override public void appendRectangle(Point2D a, Point2D b, Point2D c, Point2D d) {
            path.moveTo(a.getX(), a.getY()); path.lineTo(b.getX(), b.getY());
            path.lineTo(c.getX(), c.getY()); path.lineTo(d.getX(), d.getY()); path.closePath();
        }
        @Override public void moveTo(float x,float y) { path.moveTo(x,y); }
        @Override public void lineTo(float x,float y) { path.lineTo(x,y); }
        @Override public void curveTo(float a,float b,float c,float d,float e,float f) { path.curveTo(a,b,c,d,e,f); }
        @Override public Point2D getCurrentPoint() { return path.getCurrentPoint(); }
        @Override public void closePath() { path.closePath(); }
        @Override public void endPath() { path.reset(); }
        @Override public void strokePath() { path.reset(); }
        @Override public void fillPath(int rule) { path.reset(); }
        @Override public void fillAndStrokePath(int rule) { path.reset(); }
        @Override public void clip(int rule) { }
        @Override public void shadingFill(COSName name) { }
        double coverage(PDPage page) throws IOException {
            processPage(page);
            var box = page.getCropBox();
            images.intersect(new Area(new Rectangle2D.Double(box.getLowerLeftX(), box.getLowerLeftY(), box.getWidth(), box.getHeight())));
            // Sample union, not bounding rectangle, so separated logos do not count as a full scan.
            int hits = 0;
            for (int y=0;y<40;y++) for(int x=0;x<40;x++)
                if(images.contains(box.getLowerLeftX()+(x+0.5)*box.getWidth()/40,
                    box.getLowerLeftY()+(y+0.5)*box.getHeight()/40)) hits++;
            return hits/1600.0;
        }
    }

    private static Map<Integer, Long> characterInventory(String text) {
        Map<Integer, Long> counts = new TreeMap<>();
        if (text != null) text.codePoints().filter(c -> !Character.isWhitespace(c))
                .forEach(c -> counts.merge(c, 1L, Long::sum));
        return counts;
    }

    public boolean isOcrEnabled() {
        return ocrEnabled;
    }

    // ==========================================
    // PDF EXTRACTION
    // ==========================================

    public List<ExtractedPage> extractPdf(
            InputStream inputStream
    ) throws IOException, InterruptedException {

        Path pdfFile = Files.createTempFile(
                "knowledge-document-",
                ".pdf"
        );

        try {

            Files.copy(
                    inputStream,
                    pdfFile,
                    StandardCopyOption.REPLACE_EXISTING
            );

            try (PDDocument document =
                         Loader.loadPDF(pdfFile.toFile())) {

                PDFRenderer renderer =
                        new PDFRenderer(document);

                PositionedStripper stripper = new PositionedStripper();

                stripper.setSortByPosition(true);

                List<ExtractedPage> pages =
                        new ArrayList<>();

                log.info(
                        "Starting document extraction: {} pages",
                        document.getNumberOfPages()
                );

                // Physical table borders (vector graphics), detected once per document.
                Map<Integer, List<VectorTableExtractionService.Table>> vectorTables = Map.of();
                List<String> vectorIssues = List.of();
                if (tableEnabled) {
                    try {
                        var vectorResult = vectorTableService.extract(pdfFile.toFile());
                        vectorTables = vectorResult.tablesByPage();
                        vectorIssues = vectorResult.issues();
                    } catch (Exception ex) {
                        // Never fail ingestion because of table analysis; fall back and flag.
                        log.warn("Physical table analysis failed: {}", ex.toString());
                        vectorIssues = List.of("Physical table analysis failed; table structure not verified");
                    }
                }

                for (int i = 0;
                     i < document.getNumberOfPages();
                     i++) {

                    int pageNumber = i + 1;

                    stripper.words.clear();
                    stripper.line = 1;
                    stripper.setStartPage(pageNumber);
                    stripper.setEndPage(pageNumber);

                    String text =
                            stripper.getText(document)
                                    .strip();

                    String method = "TEXT";
                    List<OcrWord> positions = List.copyOf(stripper.words);
                    List<String> issues = new ArrayList<>();

                    long readableCharacters =
                            text.codePoints()
                                    .filter(
                                            Character::isLetterOrDigit
                                    )
                                    .count();

                    // ==========================================
                    // AUTOMATIC OCR FALLBACK
                    // ==========================================

                    double imageCoverage = 0;
                    try { imageCoverage = new ImageCoverage(document.getPage(i)).coverage(document.getPage(i)); }
                    catch (IOException | RuntimeException ex) { log.debug("Page {} image classification unavailable", pageNumber, ex); }
                    boolean imageBacked = imageCoverage >= imageCoverageThreshold;
                    boolean damagedText = text.indexOf('\uFFFD') >= 0;
                    boolean needsOcr = readableCharacters < minimumTextLength || damagedText
                            || (imageBacked && verifyImageBackedText);
                    log.info("Page {} classification: imageCoverage={}, readableCharacters={}, OCR requested={}",
                            pageNumber, imageCoverage, readableCharacters, needsOcr && ocrEnabled);
                    if (needsOcr && !ocrEnabled) issues.add("Page text requires OCR but OCR is disabled");
                    if (needsOcr && ocrEnabled) {

                        log.info(
                                "Advanced OCR started for page {}",
                                pageNumber
                        );

                        Path imageFile =
                                Files.createTempFile(
                                        "knowledge-page-",
                                        ".png"
                                );

                        try {

                            BufferedImage image =
                                    renderer.renderImageWithDPI(
                                            i,
                                            dpi,
                                            ImageType.GRAY
                                    );

                            try {

                                if (!ImageIO.write(
                                        image,
                                        "png",
                                        imageFile.toFile())) {

                                    throw new IOException(
                                            "Unable to render page "
                                            + pageNumber
                                    );
                                }

                            } finally {

                                image.flush();
                            }

                            OcrResult result =
                                    extractBestResult(imageFile);

                            if (!result.text().isBlank()) {

                                // Preserve original OCR text
                                // until reconstructed tables
                                // have been validated.

                                // Retain native text on mixed pages for manual comparison.
                                if (!text.isBlank()) {
                                    issues.add("Mixed native/OCR content requires comparison");
                                    // Keep native text and coordinates together; do not mix coordinate systems.
                                    if (!characterInventory(text).equals(characterInventory(result.text()))) {
                                        issues.add("Native and OCR character inventories differ");
                                    }
                                    // Native candidate remains the indexed text pending review.
                                } else {
                                    text = result.text();
                                }
                                if (readableCharacters == 0 && !issues.contains("Mixed native/OCR content requires comparison")) {
                                    method = "OCR";
                                    positions = result.words();
                                }
                                if (result.averageConfidence() < minimumConfidence) {
                                    issues.add("OCR page confidence below threshold");
                                }
                                if (positions.stream().anyMatch(w ->
                                        w.text().codePoints().anyMatch(Character::isDigit)
                                        && w.confidence() < minimumConfidence)) {
                                    issues.add("Low-confidence numeric OCR value");
                                }

                                log.info(
                                        "Page {} OCR completed. "
                                        + "PSM={}, confidence={}, "
                                        + "words={}",
                                        pageNumber,
                                        result.segmentationMode(),
                                        result.averageConfidence(),
                                        result.words().size()
                                );

                                // ==================================
                                // SPATIAL LAYOUT RECONSTRUCTION
                                // ==================================

                                // ==================================
                                // OCR QUALITY WARNING
                                // ==================================

                                if (result.averageConfidence()
                                        < minimumConfidence) {

                                    log.warn(
                                            "Page {} requires OCR "
                                            + "quality review. "
                                            + "Confidence: {}",
                                            pageNumber,
                                            result.averageConfidence()
                                    );
                                }
                            } else { issues.add("OCR returned empty text"); }

                        } catch (IOException ex) {
                            issues.add("OCR failed; available text retained for review");
                            log.warn("Page {} OCR failed: {}", pageNumber, ex.getMessage());
                        } finally {

                            deleteTemporaryFile(imageFile);
                        }

                    } else {

                        log.info(
                                "Page {} extracted using text layer (image-backed={})",
                                pageNumber, imageBacked
                        );
                    }

                    String originalText = text;
                    String preview = "";
                    // Native pages with physical table borders: tables come from the borders,
                    // everything else stays in reading order. Never replaced silently:
                    // a character-count check must pass or the page is flagged for review.
                    boolean gridFound = false;
                    var pageTables = vectorTables.getOrDefault(pageNumber, List.of());
                    if (tableEnabled && "TEXT".equals(method)
                            && !pageTables.isEmpty() && !positions.isEmpty()) {
                        PageComposition composed = composePage(pageNumber, positions, pageTables);
                        gridFound = true;
                        preview = composed.tableText();
                        issues.addAll(composed.issues());
                        if (composed.verified()) {
                            text = composed.text();
                        }
                        log.info("Page {} physical tables={}, verified={}, issues={}",
                                pageNumber, pageTables.size(), composed.verified(),
                                composed.issues().size());
                    }
                    if (pageNumber == 1) {
                        for (String vi : vectorIssues) issues.add(vi);
                    }
                    if (tableEnabled && !gridFound && !positions.isEmpty()) {
                        var tables = tableReconstructionService.reconstructTables(positions, minimumConfidence);
                        if (!tables.isEmpty()) {
                            preview = tableReconstructionService.generatePreview(tables);
                            issues.add("Candidate table relationships require verification");
                            for (var candidate : tables) {
                                log.info("Page {} spatial candidate: rows={}, columns={}, confidence={}, requiresReview={}",
                                        pageNumber, candidate.rows().size(), candidate.columns().size(),
                                        candidate.averageConfidence(), candidate.requiresReview());
                            }
                        }
                    }
                    if (layoutPreviewEnabled && log.isDebugEnabled() && !positions.isEmpty()) {
                        log.debug("Page {} spatial candidate:\n{}", pageNumber, spatialLayoutService.reconstructText(positions));
                    }
                    if (tablePreviewEnabled && log.isDebugEnabled() && !preview.isBlank()) {
                        log.debug("Page {} table candidate:\n{}", pageNumber, preview);
                    }
                    pages.add(new ExtractedPage(pageNumber, text, method,
                            originalText, preview, issues));
                }

                log.info(
                        "Document extraction completed: {} pages",
                        pages.size()
                );

                return pages;
            }

        } finally {

            deleteTemporaryFile(pdfFile);
        }
    }

    // ==========================================
    // PHYSICAL TABLE COMPOSITION
    // ==========================================

    private record PageComposition(String text, String tableText, boolean verified, List<String> issues) {}

    private PageComposition composePage(
            int pageNumber,
            List<OcrWord> positions,
            List<VectorTableExtractionService.Table> tables
    ) {
        List<String> issues = new ArrayList<>();

        // Words outside every table, grouped by the stripper's own line numbers.
        TreeMap<Integer, List<OcrWord>> outside = new TreeMap<>();
        long allChars = 0, outsideChars = 0;
        StringBuilder sourceInventory = new StringBuilder();
        StringBuilder extractedInventory = new StringBuilder();
        for (OcrWord w : positions) {
            allChars += alnum(w.text());
            sourceInventory.append(w.text());
            double cx = (w.left() + w.width() / 2.0) / 10.0;
            double cy = (w.top() + w.height() / 2.0) / 10.0;
            boolean inTable = tables.stream().anyMatch(t -> t.contains(cx, cy));
            if (!inTable) {
                outside.computeIfAbsent(w.lineNumber(), k -> new ArrayList<>()).add(w);
                outsideChars += alnum(w.text());
                extractedInventory.append(w.text());
            }
        }

        record Line(double top, String text) {}
        List<Line> lines = new ArrayList<>();
        for (List<OcrWord> ws : outside.values()) {
            ws.sort(Comparator.comparingInt(OcrWord::left));
            StringBuilder sb = new StringBuilder();
            double top = Double.MAX_VALUE;
            for (OcrWord w : ws) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(w.text());
                top = Math.min(top, w.top() / 10.0);
            }
            lines.add(new Line(top, sb.toString()));
        }
        lines.sort(Comparator.comparingDouble(Line::top));

        long tableChars = 0;
        List<String> tableBlocks = new ArrayList<>();
        List<Double> tableTops = new ArrayList<>();
        int n = 1;
        for (var t : tables) {
            for (var c : t.cells()) { tableChars += alnum(c.text()); if(c.text()!=null) extractedInventory.append(c.text()); }
            for (String ti : t.issues()) issues.add(ti);
            String title = "Table " + n + " on page " + pageNumber;
            for (int i = lines.size() - 1; i >= 0; i--) {              // nearest line above the table
                if (lines.get(i).top() < t.y0() && t.y0() - lines.get(i).top() <= 60
                        && lines.get(i).text().length() <= 90) {
                    title = lines.get(i).text();
                    break;
                }
            }
            tableBlocks.add(String.join("\n", vectorTableService.render(t, title, issues)));
            tableTops.add(t.y0());
            n++;
        }

        // Preservation check on characters (not tokens): every character must appear once.
        if (!characterInventory(sourceInventory.toString()).equals(characterInventory(extractedInventory.toString()))) {
            issues.add("Page " + pageNumber + ": table extraction changed the amount of text ("
                    + allChars + " source characters, " + (outsideChars + tableChars)
                    + " extracted); structure not verified");
        }

        StringBuilder text = new StringBuilder();
        int next = 0;
        for (Line line : lines) {
            while (next < tableBlocks.size() && tableTops.get(next) <= line.top()) {
                text.append(tableBlocks.get(next++)).append('\n');
            }
            text.append(line.text()).append('\n');
        }
        while (next < tableBlocks.size()) text.append(tableBlocks.get(next++)).append('\n');

        boolean verified = issues.isEmpty();
        // Unverified pages keep the original text; the table candidate is kept as preview.
        return new PageComposition(text.toString().strip(),
                String.join("\n", tableBlocks), verified, issues);
    }

    private static long alnum(String s) {
        return s == null ? 0 : s.codePoints().filter(Character::isLetterOrDigit).count();
    }

    // ==========================================
    // SPATIAL LAYOUT PROCESSING
    // ==========================================

    private void processSpatialLayout(
            int pageNumber,
            List<OcrWord> words
    ) {

        List<SpatialLayoutService.LayoutRow> spatialRows =
                spatialLayoutService.reconstructRows(words);

        log.info(
                "Page {} spatial reconstruction: {} rows",
                pageNumber,
                spatialRows.size()
        );

        if (layoutPreviewEnabled
                && log.isDebugEnabled()) {

            String spatialText =
                    spatialLayoutService.reconstructText(words);

            if (!spatialText.isBlank()) {

                log.debug(
                        "\n========================================"
                        + "\nSPATIAL LAYOUT PREVIEW - PAGE {}"
                        + "\n========================================"
                        + "\n{}"
                        + "\n========================================",
                        pageNumber,
                        spatialText
                );
            }
        }
    }

    // ==========================================
    // INTELLIGENT TABLE PROCESSING
    // ==========================================

    private void processTableReconstruction(
            int pageNumber,
            List<OcrWord> words
    ) {

        List<TableReconstructionService.ReconstructedTable>
                reconstructedTables =
                tableReconstructionService.reconstructTables(
                        words,
                        minimumConfidence
                );

        log.info(
                "Page {} table reconstruction completed: "
                + "{} potential tables detected",
                pageNumber,
                reconstructedTables.size()
        );

        if (reconstructedTables.isEmpty()) {

            log.info(
                    "No potential tables detected on page {}",
                    pageNumber
            );

            return;
        }

        int tableNumber = 1;

        for (var table : reconstructedTables) {

            long missingCells =
                    table.rows()
                            .stream()
                            .flatMap(
                                    row -> row.cells().stream()
                            )
                            .filter(
                                    cell -> cell.missing()
                            )
                            .count();

            long reviewCells =
                    table.rows()
                            .stream()
                            .flatMap(
                                    row -> row.cells().stream()
                            )
                            .filter(
                                    cell -> cell.requiresReview()
                            )
                            .count();

            log.info(
                    "Page {} Table {}: "
                    + "columns={}, rows={}, "
                    + "confidence={}, missingCells={}, "
                    + "reviewCells={}, requiresReview={}",
                    pageNumber,
                    tableNumber++,
                    table.columns().size(),
                    table.rows().size(),
                    table.averageConfidence(),
                    missingCells,
                    reviewCells,
                    table.requiresReview()
            );
        }

        if (tablePreviewEnabled
                && log.isDebugEnabled()) {

            String tablePreview =
                    tableReconstructionService.generatePreview(
                            reconstructedTables
                    );

            log.debug(
                    "\n========================================"
                    + "\nTABLE RECONSTRUCTION PREVIEW - PAGE {}"
                    + "\n========================================"
                    + "\n{}"
                    + "\n========================================",
                    pageNumber,
                    tablePreview
            );
        }
    }

    // ==========================================
    // MULTI-PASS OCR
    // ==========================================

    public OcrResult extractBestResult(
            Path image
    ) throws IOException, InterruptedException {

        if (!ocrEnabled) {

            throw new IOException(
                    "OCR is disabled"
            );
        }

        if (!Files.isRegularFile(image)) {

            throw new IOException(
                    "Invalid OCR image"
            );
        }

        Path processedImage = null;

        try {

            OcrResult initial = null;
            try {
                initial = runOcr(image, segmentationMode);
                if ((adaptiveOcrEnabled || !multiPassEnabled) && !initial.text().isBlank() && initial.words().size() >= 20
                        && initial.averageConfidence() >= Math.max(90, minimumConfidence)
                        && initial.words().stream().noneMatch(w -> w.confidence() < minimumConfidence
                            && w.text().codePoints().anyMatch(Character::isDigit))) {
                    log.info("OCR initial candidate accepted: confidence={}", initial.averageConfidence());
                    return initial;
                }
            } catch (IOException ex) { log.warn("Initial OCR attempt failed: {}", ex.getMessage()); }
            List<Path> candidates =
                    new ArrayList<>();

            candidates.add(image);

            if (preprocessingEnabled) {

                try {

                    processedImage =
                            preprocessImage(image);

                    candidates.add(processedImage);

                } catch (IOException e) {

                    log.warn(
                            "Image preprocessing failed. "
                            + "Continuing with original image: {}",
                            e.getMessage()
                    );
                }
            }

            int[] modes = multiPassEnabled
                    ? new int[]{3, 4, 6, 11}
                    : new int[]{segmentationMode};

            List<OcrResult> results =
                    new ArrayList<>();

            if (initial != null && !initial.text().isBlank()) results.add(initial);
            for (Path candidate : candidates) {

                for (int mode : modes) {
                    if (candidate.equals(image) && mode == segmentationMode && initial != null) continue;

                    try {

                        OcrResult result =
                                runOcr(candidate, mode);

                        if (!result.text().isBlank()) {

                            results.add(result);

                            log.info(
                                    "OCR candidate: "
                                    + "PSM={}, confidence={}, "
                                    + "words={}, score={}",
                                    mode,
                                    result.averageConfidence(),
                                    result.words().size(),
                                    result.qualityScore()
                            );
                        }

                    } catch (IOException e) {

                        log.warn(
                                "OCR candidate failed: "
                                + "PSM={}, {}",
                                mode,
                                e.getMessage()
                        );
                    }
                }
            }

            if (results.isEmpty()) {

                throw new IOException(
                        "All OCR candidates failed "
                        + "or returned empty content"
                );
            }

            OcrResult bestResult =
                    results.stream()
                            .max(
                                    Comparator.comparingDouble(
                                            OcrResult::qualityScore
                                    )
                            )
                            .orElseThrow();

            log.info(
                    "Best OCR candidate selected: "
                    + "PSM={}, confidence={}, score={}",
                    bestResult.segmentationMode(),
                    bestResult.averageConfidence(),
                    bestResult.qualityScore()
            );

            return bestResult;

        } finally {

            deleteTemporaryFile(processedImage);
        }
    }

    // ==========================================
    // IMAGE PREPROCESSING
    // ==========================================

    private Path preprocessImage(
            Path imagePath
    ) throws IOException {

        BufferedImage original =
                ImageIO.read(imagePath.toFile());

        if (original == null) {

            throw new IOException(
                    "Unable to read OCR image"
            );
        }

        int width = original.getWidth();
        int height = original.getHeight();

        BufferedImage processed =
                new BufferedImage(
                        width,
                        height,
                        BufferedImage.TYPE_BYTE_GRAY
                );

        Path output = null;
        boolean success = false;

        try {

            int[] histogram = new int[256];

            for (int y = 0; y < height; y++) {

                for (int x = 0; x < width; x++) {

                    int gray =
                            grayscale(
                                    original.getRGB(x, y)
                            );

                    histogram[gray]++;
                }
            }

            long totalPixels =
                    (long) width * height;

            long cutoff =
                    Math.max(1, totalPixels / 100);

            long count = 0;

            int low = 0;
            int high = 255;

            for (int i = 0; i < 256; i++) {

                count += histogram[i];

                if (count >= cutoff) {

                    low = i;
                    break;
                }
            }

            count = 0;

            for (int i = 255; i >= 0; i--) {

                count += histogram[i];

                if (count >= cutoff) {

                    high = i;
                    break;
                }
            }

            WritableRaster raster =
                    processed.getRaster();

            for (int y = 0; y < height; y++) {

                for (int x = 0; x < width; x++) {

                    int gray =
                            grayscale(
                                    original.getRGB(x, y)
                            );

                    int adjusted = gray;

                    if (high > low) {

                        adjusted =
                                (gray - low) * 255
                                / (high - low);
                    }

                    adjusted = Math.max(
                            0,
                            Math.min(255, adjusted)
                    );

                    raster.setSample(
                            x,
                            y,
                            0,
                            adjusted
                    );
                }
            }

            output = Files.createTempFile(
                    "knowledge-enhanced-",
                    ".png"
            );

            if (!ImageIO.write(
                    processed,
                    "png",
                    output.toFile())) {

                throw new IOException(
                        "Unable to save enhanced image"
                );
            }

            success = true;

            log.info(
                    "OCR image preprocessing completed: "
                    + "{}x{} pixels",
                    width,
                    height
            );

            return output;

        } finally {

            original.flush();
            processed.flush();

            if (!success && output != null) {

                deleteTemporaryFile(output);
            }
        }
    }

    // ==========================================
    // GRAYSCALE CONVERSION
    // ==========================================

    private int grayscale(int rgb) {

        int red = (rgb >> 16) & 255;
        int green = (rgb >> 8) & 255;
        int blue = rgb & 255;

        return (
                299 * red
                + 587 * green
                + 114 * blue
        ) / 1000;
    }

    // ==========================================
    // TESSERACT EXECUTION
    // ==========================================

    private OcrResult runOcr(
            Path image,
            int mode
    ) throws IOException, InterruptedException {

        Path directory =
                Files.createTempDirectory(
                        "knowledge-ocr-"
                );

        Path outputBase =
                directory.resolve("result");

        Path textFile =
                directory.resolve("result.txt");

        Path tsvFile =
                directory.resolve("result.tsv");

        Path logFile =
                directory.resolve("ocr.log");

        Process process = null;

        try {

            ProcessBuilder builder =
                    new ProcessBuilder(
                            executable,
                            image.toAbsolutePath().toString(),
                            outputBase.toString(),
                            "-l",
                            language,
                            "--oem",
                            String.valueOf(engineMode),
                            "--psm",
                            String.valueOf(mode),
                            "--dpi",
                            String.valueOf(dpi),
                            "-c",
                            "preserve_interword_spaces=1",
                            "txt",
                            "tsv"
                    );

            builder.redirectErrorStream(true);

            builder.redirectOutput(
                    logFile.toFile()
            );

            process = builder.start();

            boolean completed =
                    process.waitFor(
                            timeoutSeconds,
                            TimeUnit.SECONDS
                    );

            if (!completed) {

                process.destroyForcibly();

                process.waitFor(
                        5,
                        TimeUnit.SECONDS
                );

                throw new IOException(
                        "OCR processing timed out"
                );
            }

            if (process.exitValue() != 0) {

                throw new IOException(
                        "Tesseract failed with exit code "
                        + process.exitValue()
                );
            }

            if (!Files.exists(textFile)
                    || !Files.exists(tsvFile)) {

                throw new IOException(
                        "OCR output files are missing"
                );
            }

            String text =
                    Files.readString(
                            textFile,
                            StandardCharsets.UTF_8
                    ).strip();

            List<OcrWord> words =
                    parseTsv(tsvFile);

            double confidence =
                    words.stream()
                            .mapToDouble(
                                    OcrWord::confidence
                            )
                            .average()
                            .orElse(0);

            double score =
                    calculateQualityScore(
                            words,
                            confidence
                    );

            // Preserve coordinates whenever either
            // layout or table reconstruction is enabled.

            return new OcrResult(
                    text,
                    List.copyOf(words),
                    confidence,
                    mode,
                    score
            );

        } finally {

            if (process != null
                    && process.isAlive()) {

                process.destroyForcibly();
            }

            deleteTemporaryFile(textFile);
            deleteTemporaryFile(tsvFile);
            deleteTemporaryFile(logFile);
            deleteTemporaryFile(directory);
        }
    }

    // ==========================================
    // TSV SPATIAL DATA PARSER
    // ==========================================

    private List<OcrWord> parseTsv(
            Path tsvFile
    ) throws IOException {

        List<OcrWord> words =
                new ArrayList<>();

        List<String> lines =
                Files.readAllLines(
                        tsvFile,
                        StandardCharsets.UTF_8
                );

        for (int i = 1; i < lines.size(); i++) {

            String[] columns =
                    lines.get(i).split("\t", 12);

            if (columns.length < 12) {
                continue;
            }

            try {

                int level =
                        Integer.parseInt(columns[0]);

                if (level != 5) {
                    continue;
                }

                String text =
                        columns[11].strip();

                double confidence =
                        Double.parseDouble(columns[10]);

                if (text.isBlank()
                        || !Double.isFinite(confidence)
                        || confidence < 0
                        || confidence > 100) {

                    continue;
                }

                int left =
                        Integer.parseInt(columns[6]);

                int top =
                        Integer.parseInt(columns[7]);

                int width =
                        Integer.parseInt(columns[8]);

                int height =
                        Integer.parseInt(columns[9]);

                if (left < 0
                        || top < 0
                        || width <= 0
                        || height <= 0) {

                    continue;
                }

                words.add(
                        new OcrWord(
                                text,
                                left,
                                top,
                                width,
                                height,
                                confidence,
                                Integer.parseInt(columns[2]),
                                Integer.parseInt(columns[3]),
                                Integer.parseInt(columns[4])
                        )
                );

            } catch (NumberFormatException e) {

                log.debug(
                        "Skipping invalid OCR TSV row {}",
                        i
                );
            }
        }

        return words;
    }

    // ==========================================
    // OCR QUALITY SCORING
    // ==========================================

    private double calculateQualityScore(
            List<OcrWord> words,
            double averageConfidence
    ) {

        if (words.isEmpty()) {
            return 0;
        }

        long readableWords =
                words.stream()
                        .filter(word ->
                                word.text()
                                        .codePoints()
                                        .anyMatch(
                                                Character::isLetterOrDigit
                                        )
                        )
                        .count();

        long confidentWords =
                words.stream()
                        .filter(word ->
                                word.confidence()
                                        >= minimumConfidence
                        )
                        .count();

        double readableRatio =
                (double) readableWords
                / words.size();

        double confidenceRatio =
                (double) confidentWords
                / words.size();

        double coverageScore =
                Math.log1p(readableWords);

        return (
                averageConfidence * 0.60
                + confidenceRatio * 100 * 0.25
                + readableRatio * 100 * 0.15
        ) * coverageScore;
    }

    // ==========================================
    // SAFE TEMPORARY FILE CLEANUP
    // ==========================================

    private void deleteTemporaryFile(Path path) {

        if (path == null) {
            return;
        }

        try {

            Files.deleteIfExists(path);

        } catch (IOException e) {

            log.warn(
                    "Unable to delete temporary OCR file: {}",
                    path.getFileName()
            );
        }
    }

    // ==========================================
    // EXISTING METHOD COMPATIBILITY
    // ==========================================

    public String extractImageText(
            Path image
    ) throws IOException, InterruptedException {

        return extractBestResult(image).text();
    }
}