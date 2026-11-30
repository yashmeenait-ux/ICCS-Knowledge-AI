package com.iccs.knowledge_ai.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.stereotype.Service;

import java.awt.geom.Point2D;
import java.io.File;
import java.io.IOException;
import java.util.*;

/**
 * NEW FILE. Border-based table extraction for native-text PDFs.
 *
 * Why: in the ICCS policy PDFs the table borders are drawn as thin FILLED RECTANGLES
 * (about 0.5 pt), not stroked lines. A detector that only looks for lines sees no
 * table. Rules are therefore collected from both rectangles and lines, grouped into
 * connected tables, and every word is assigned to a cell by its coordinates, so empty
 * cells, multi-line cells and merged cells survive.
 *
 * STATUS: original algorithm verified in a Python prototype against the real Attendance PDF
 * (3 tables, 19 grade rows each). THIS MODIFIED JAVA FILE HAS NOT BEEN COMPILED OR RUN by the
 * author (no JDK/Maven available). Compile and run the tests first.
 *
 * Limits: unrotated pages only (rotation != 0 is reported as an issue); borderless and
 * scanned tables are out of scope and keep using the existing fallback path.
 */
@Service
public class VectorTableExtractionService {

    private static final double THICKNESS = 2.5;   // max thickness of a rule, in points
    private static final double TOL = 2.0;         // snapping / touching tolerance

    public record Word(String text, double x0, double x1, double top, double bottom) {}

    public record Cell(int row0, int row1, int col0, int col1,
                       double x0, double y0, double x1, double y1,
                       String text, boolean wrappedJoin) {
        public boolean merged() { return row1 > row0 || col1 > col0; }
    }

    public record Table(String id, int page, int rows, int cols,
                        double x0, double y0, double x1, double y1,
                        List<Cell> cells, List<String> issues) {

        /** Dense grid; a merged cell puts its text in its top-left slot only. */
        public String[][] grid() {
            String[][] g = new String[rows][cols];
            for (String[] r : g) Arrays.fill(r, "");
            for (Cell c : cells) g[c.row0()][c.col0()] = c.text();
            return g;
        }

        public boolean contains(double x, double y) {
            return x >= x0 && x <= x1 && y >= y0 && y <= y1;
        }
    }

    public record Result(Map<Integer, List<Table>> tablesByPage, List<String> issues) {}

    private record HSeg(double x0, double x1, double y) {}
    private record VSeg(double y0, double y1, double x) {}

    // ------------------------------------------------------------------ public API

    public Result extract(File pdf) throws IOException {
        Map<Integer, List<Table>> byPage = new LinkedHashMap<>();
        List<String> issues = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            for (int p = 0; p < doc.getNumberOfPages(); p++) {
                PDPage page = doc.getPage(p);
                if (page.getRotation() % 360 != 0) {
                    issues.add("Page " + (p + 1) + ": rotated page, physical table borders were not analysed");
                    continue;
                }
                RuleCollector rc = new RuleCollector(page);
                rc.processPage(page);
                List<Component> comps = components(rc.h, rc.v);
                if (comps.isEmpty()) continue;
                List<Word> words = readWords(doc, p + 1);
                List<Table> tables = new ArrayList<>();
                int t = 1;
                for (Component c : comps) {
                    if (snap(c.v().stream().map(VSeg::x).toList()).size() < 2
                            || snap(c.h().stream().map(HSeg::y).toList()).size() < 3) continue;
                    Table table = build(c, words, p + 1, t++);
                    if (table.cells().stream().noneMatch(cell -> !cell.text().isBlank())) continue;
                    tables.add(table);
                }
                byPage.put(p + 1, tables);
            }
        }
        return new Result(byPage, issues);
    }

    // ----------------------------------------------------------------- rendering

    /**
     * Renders a table as marker lines understood by ContextAwareChunkingService:
     * [Table: title], [Table columns: a | b | c], then one self-contained line per row,
     * "rowId | Header: value | Header: value | (all other columns empty)".
     * Empty cells are stated explicitly, never silently dropped.
     */
    public List<String> render(Table t, String title, List<String> issuesOut) {
        List<String> out = new ArrayList<>();
        Cell[][] owner = new Cell[t.rows()][t.cols()];
        for (Cell c : t.cells())
            for (int r = c.row0(); r <= c.row1(); r++)
                for (int k = c.col0(); k <= c.col1(); k++) owner[r][k] = c;

        boolean header = looksLikeHeader(t, owner);
        String[] names = new String[t.cols()];
        for (int k = 0; k < t.cols(); k++) {
            String n = header && owner[0][k] != null ? headerLabel(owner[0][k].text()) : "";
            names[k] = n.isEmpty() ? "Column " + (k + 1) : n;
        }
        if (!header) {
            issuesOut.add("Page " + t.page() + ", " + t.id()
                    + ": header row could not be determined, generic column names used");
        }
        out.add("[Table: " + title + "]");
        out.add("[Table columns: " + String.join(" | ", names) + "]");

        for (int r = header ? 1 : 0; r < t.rows(); r++) {
            StringBuilder sb = new StringBuilder();
            int empty = 0;
            Set<Cell> shown = new HashSet<>();
            for (int k = 0; k < t.cols(); k++) {
                Cell c = owner[r][k];
                if (c == null) {
                    if (sb.length() > 0) sb.append(" | ");
                    sb.append(names[k]).append(": [MISSING CELL]");
                    issuesOut.add("Page " + t.page() + ", " + t.id() + ": unmapped cell at row " + (r+1) + ", column " + (k+1));
                    continue;
                }
                if (!shown.add(c)) continue;
                String v = c.text().strip();
                if (v.isEmpty()) { empty++; continue; }
                String label = c.col1() > c.col0()
                        ? names[c.col0()] + " to " + names[c.col1()] : names[k];
                if (sb.length() > 0) sb.append(" | ");
                sb.append(k == 0 ? v : label + ": " + v);
            }
            if (sb.length() == 0) continue;                       // fully empty row
            if (empty > 0) sb.append(" | (all other columns empty)");
            out.add(sb.toString());
        }
        return out;
    }

    /** Normalize layout whitespace and repair narrow slash-delimited header wraps.
     * Restrict repair to a single trailing lowercase character in a compound label.
     * Body values are never modified by this header-only heuristic.
     */
    private static String headerLabel(String text) {
        return text.strip().replaceAll("(?U)\\s+", " ")
                .replaceAll("(?U)([\\p{L}]+/[\\p{L}]{2,}) ([\\p{Ll}])$", "$1$2");
    }

    private static boolean looksLikeHeader(Table t, Cell[][] owner) {
        if (t.rows() < 2 || t.cols() < 2) return false;
        int filled = 0;
        for (int k = 0; k < t.cols(); k++) {
            Cell c = owner[0][k];
            if (c == null) continue;
            String v = c.text().strip();
            if (v.isEmpty()) continue;
            if (!v.codePoints().anyMatch(Character::isLetter)) continue; // numeric-only values are not labels
            filled++;
        }
        return filled * 2 >= t.cols();
    }

    // ------------------------------------------------------------ rule collection

    private static final class RuleCollector extends PDFGraphicsStreamEngine {
        final List<HSeg> h = new ArrayList<>();
        final List<VSeg> v = new ArrayList<>();
        private final double pageHeight;
        private final List<List<Point2D>> pendingRects = new ArrayList<>();
        private final List<HSeg> pendingH = new ArrayList<>();
        private final List<VSeg> pendingV = new ArrayList<>();
        private Point2D cur;
        private Point2D subpathStart;

        RuleCollector(PDPage page) {
            super(page);
            this.pageHeight = page.getCropBox().getHeight();
        }

        private void addBox(double xa, double xb, double ya, double yb) {
            double x0 = Math.min(xa, xb), x1 = Math.max(xa, xb);
            double top = pageHeight - Math.max(ya, yb), bot = pageHeight - Math.min(ya, yb);
            double w = x1 - x0, hgt = bot - top;
            if (Math.max(w, hgt) < THICKNESS || Math.min(w, hgt) >= THICKNESS) return;
            if (w > hgt) h.add(new HSeg(x0, x1, (top + bot) / 2));
            else v.add(new VSeg(top, bot, (x0 + x1) / 2));
        }

        private void flushRect() {
            for (List<Point2D> rect : pendingRects) {
                double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE;
                double minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
                for (Point2D p : rect) {
                    minX = Math.min(minX, p.getX()); maxX = Math.max(maxX, p.getX());
                    minY = Math.min(minY, p.getY()); maxY = Math.max(maxY, p.getY());
                }
                addBox(minX, maxX, minY, maxY);
            }
            pendingRects.clear();
        }

        @Override public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
            pendingRects.add(List.of(p0, p1, p2, p3));
        }
        @Override public void fillPath(int rule) { flushRect(); clearPending(); }
        @Override public void fillAndStrokePath(int rule) { flushRect(); commitLines(); }
        @Override public void strokePath() { flushRect(); commitLines(); }
        @Override public void endPath() { pendingRects.clear(); clearPending(); }
        private void clearPending() { pendingH.clear(); pendingV.clear(); cur = null; subpathStart = null; }
        private void commitLines() { h.addAll(pendingH); v.addAll(pendingV); clearPending(); }

        @Override public void moveTo(float x, float y) {
            cur = new Point2D.Double(x, y); subpathStart = cur;
        }
        @Override public void lineTo(float x, float y) {
            Point2D n = new Point2D.Double(x, y);
            if (cur != null) {
                double dx = Math.abs(n.getX() - cur.getX()), dy = Math.abs(n.getY() - cur.getY());
                if (dy < 1 && dx >= THICKNESS) {
                    pendingH.add(new HSeg(Math.min(cur.getX(), n.getX()), Math.max(cur.getX(), n.getX()),
                            pageHeight - n.getY()));
                } else if (dx < 1 && dy >= THICKNESS) {
                    pendingV.add(new VSeg(pageHeight - Math.max(cur.getY(), n.getY()),
                            pageHeight - Math.min(cur.getY(), n.getY()), n.getX()));
                }
            }
            cur = n;
        }
        @Override public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
            cur = new Point2D.Double(x3, y3);
        }
        @Override public Point2D getCurrentPoint() { return cur; }
        @Override public void closePath() { cur = subpathStart; }
        @Override public void clip(int rule) {}
        @Override public void drawImage(PDImage image) {}
        @Override public void shadingFill(COSName shadingName) {}
    }

    // --------------------------------------------------------------------- words

    private static List<Word> readWords(PDDocument doc, int pageNo) throws IOException {
        List<Word> out = new ArrayList<>();
        PDFTextStripper s = new PDFTextStripper() {
            @Override
            protected void writeString(String text, List<TextPosition> pos) {
                StringBuilder sb = new StringBuilder();
                double x0 = 0, x1 = 0, top = 0, bot = 0;
                for (TextPosition tp : pos) {
                    String u = tp.getUnicode();
                    if (u == null || u.isBlank()) {
                        if (sb.length() > 0) { out.add(new Word(sb.toString(), x0, x1, top, bot)); sb.setLength(0); }
                        continue;
                    }
                    if (sb.length() == 0) {
                        x0 = tp.getXDirAdj();
                        top = tp.getYDirAdj() - tp.getHeightDir();
                        bot = tp.getYDirAdj();
                    }
                    x1 = tp.getXDirAdj() + tp.getWidthDirAdj();
                    sb.append(u);
                }
                if (sb.length() > 0) out.add(new Word(sb.toString(), x0, x1, top, bot));
            }
        };
        s.setStartPage(pageNo);
        s.setEndPage(pageNo);
        s.setSortByPosition(true);
        s.getText(doc);
        return out;
    }

    // ------------------------------------------------------------ table components

    private record Component(List<HSeg> h, List<VSeg> v) {}

    private static List<Component> components(List<HSeg> h, List<VSeg> v) {
        int n = h.size() + v.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        for (int i = 0; i < h.size(); i++) {
            HSeg a = h.get(i);
            for (int j = 0; j < v.size(); j++) {
                VSeg b = v.get(j);
                if (a.x0() - TOL <= b.x() && b.x() <= a.x1() + TOL
                        && b.y0() - TOL <= a.y() && a.y() <= b.y1() + TOL) {
                    union(parent, i, h.size() + j);
                }
            }
        }
        Map<Integer, Component> map = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            Component c = map.computeIfAbsent(find(parent, i),
                    k -> new Component(new ArrayList<>(), new ArrayList<>()));
            if (i < h.size()) c.h().add(h.get(i)); else c.v().add(v.get(i - h.size()));
        }
        List<Component> out = new ArrayList<>();
        for (Component c : map.values()) if (c.h().size() >= 3 && c.v().size() >= 2) out.add(c);
        out.sort(Comparator.comparingDouble(c -> c.h().stream().mapToDouble(HSeg::y).min().orElse(0)));
        return out;
    }

    private static int find(int[] p, int a) { while (p[a] != a) { p[a] = p[p[a]]; a = p[a]; } return a; }
    private static void union(int[] p, int a, int b) { p[find(p, a)] = find(p, b); }

    private static List<Double> snap(Collection<Double> vals) {
        List<Double> sorted = new ArrayList<>(vals);
        Collections.sort(sorted);
        List<Double> out = new ArrayList<>();
        for (double x : sorted) if (out.isEmpty() || x - out.get(out.size() - 1) > TOL) out.add(x);
        return out;
    }

    // ---------------------------------------------------------------- grid building

    private static Table build(Component comp, List<Word> words, int page, int tid) {
        List<Double> xs = snap(comp.v().stream().map(VSeg::x).toList());
        List<Double> ys = snap(comp.h().stream().map(HSeg::y).toList());
        int nr = ys.size() - 1, nc = xs.size() - 1;
        String id = "p" + page + "t" + tid;
        List<String> issues = new ArrayList<>();

        Map<Long, Integer> owner = new HashMap<>();
        List<int[]> boxes = new ArrayList<>();                     // r0, r1, c0, c1
        for (int r = 0; r < nr; r++) {
            for (int c = 0; c < nc; c++) {
                if (owner.containsKey(key(r, c))) continue;
                int c2 = c;
                while (c2 + 1 < nc && !owner.containsKey(key(r, c2 + 1))
                        && !hasV(comp, xs, ys, r, c2 + 1)) c2++;
                int r2 = r;
                while (r2 + 1 < nr) {
                    boolean clear = true;
                    for (int cc = c; cc <= c2; cc++) {
                        if (owner.containsKey(key(r2 + 1, cc)) || hasH(comp, xs, ys, r2 + 1, cc)
                                || (cc > c && hasV(comp, xs, ys, r2 + 1, cc))) { clear = false; break; }
                    }
                    if (!clear) break;
                    r2++;
                }
                for (int rr = r; rr <= r2; rr++)
                    for (int cc = c; cc <= c2; cc++) owner.put(key(rr, cc), boxes.size());
                boxes.add(new int[]{r, r2, c, c2});
            }
        }

        double bx0 = xs.get(0), bx1 = xs.get(nc), by0 = ys.get(0), by1 = ys.get(nr);
        List<List<Word>> bucket = new ArrayList<>();
        for (int i = 0; i < boxes.size(); i++) bucket.add(new ArrayList<>());
        for (Word w : words) {
            double cx = (w.x0() + w.x1()) / 2, cy = (w.top() + w.bottom()) / 2;
            if (cx < bx0 || cx > bx1 || cy < by0 || cy > by1) continue;
            int col = locate(xs, cx), row = locate(ys, cy);
            Integer idx = (col < 0 || row < 0) ? null : owner.get(key(row, col));
            if (idx == null) {
                issues.add("Page " + page + ", " + id + ": text '" + w.text() + "' lies on a cell border and was not assigned");
                continue;
            }
            bucket.get(idx).add(w);
            checkStraddle(comp, w, page, id, issues);
        }

        List<Cell> cells = new ArrayList<>();
        for (int i = 0; i < boxes.size(); i++) {
            int[] b = boxes.get(i);
            double x0 = xs.get(b[2]), x1 = xs.get(b[3] + 1);
            boolean[] joined = new boolean[1];
            String text = joinCell(bucket.get(i), x0, x1, joined);
            cells.add(new Cell(b[0], b[1], b[2], b[3], x0, ys.get(b[0]), x1, ys.get(b[1] + 1), text, joined[0]));
        }
        return new Table(id, page, nr, nc, bx0, by0, bx1, by1, cells, issues);
    }

    /** A word crossing a vertical rule means its cell assignment is ambiguous. */
    private static void checkStraddle(Component comp, Word w, int page, String id, List<String> issues) {
        double mid = (w.top() + w.bottom()) / 2;
        for (VSeg s : comp.v()) {
            if (s.y0() <= mid && mid <= s.y1() && w.x0() + 1 < s.x() && s.x() < w.x1() - 1) {
                issues.add("Page " + page + ", " + id + ": text '" + w.text() + "' crosses a column border");
                return;
            }
        }
    }

    private static long key(int r, int c) { return ((long) r << 32) | c; }

    private static int locate(List<Double> edges, double v) {
        if (v < edges.get(0) || v > edges.get(edges.size()-1)) return -1;
        int i = Collections.binarySearch(edges, v);
        if (i >= 0) return Math.min(i, edges.size()-2);
        return -i - 2;
    }

    private static boolean hasV(Component comp, List<Double> xs, List<Double> ys, int r, int c) {
        double mid = (ys.get(r) + ys.get(r + 1)) / 2;
        return comp.v().stream().anyMatch(s -> Math.abs(s.x() - xs.get(c)) <= TOL
                && s.y0() - TOL <= mid && mid <= s.y1() + TOL);
    }

    private static boolean hasH(Component comp, List<Double> xs, List<Double> ys, int r, int c) {
        double mid = (xs.get(c) + xs.get(c + 1)) / 2;
        return comp.h().stream().anyMatch(s -> Math.abs(s.y() - ys.get(r)) <= TOL
                && s.x0() - TOL <= mid && mid <= s.x1() + TOL);
    }

    private static boolean allH(Component comp, List<Double> xs, List<Double> ys, int r, int c0, int c1) {
        for (int c = c0; c <= c1; c++) if (!hasH(comp, xs, ys, r, c)) return false;
        return true;
    }

    /** Join physical text lines without guessing repairs to source values. */
    private static String joinCell(List<Word> ws, double x0, double x1, boolean[] joined) {
        if (ws.isEmpty()) return "";
        TreeMap<Long, List<Word>> lines = new TreeMap<>();
        for (Word w : ws) lines.computeIfAbsent(Math.round(w.top()), k -> new ArrayList<>()).add(w);
        StringBuilder sb = new StringBuilder();
        for (List<Word> line : lines.values()) {
            line.sort(Comparator.comparingDouble(Word::x0));
            for (Word w : line) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(w.text());
            }
        }
        return sb.toString();
    }
}