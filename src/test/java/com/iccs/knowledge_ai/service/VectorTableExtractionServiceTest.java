package com.iccs.knowledge_ai.service;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * NEW FILE: src/test/java/com/iccs/knowledge_ai/service/VectorTableExtractionServiceTest.java
 *
 * Fixture: copy the original Attendance Policy PDF to
 *   src/test/resources/policies/attendance.pdf
 * Without the fixture the tests are skipped (not failed).
 *
 * NOT EXECUTED by the author (no JDK/Maven available). The same assertions were checked
 * with the Python prototype (grid_prototype.py) against the real PDF.
 */
class VectorTableExtractionServiceTest {

    private static final List<String> GRADES = List.of(
            "W1", "W2", "W3", "W4", "W5", "S1", "S2", "S3", "M1", "M2",
            "M3", "M4", "M5", "M6", "L1", "L2", "L3", "L4", "L5");

    private static VectorTableExtractionService.Result result;

    @BeforeAll
    static void load() throws Exception {
        File pdf = new File("src/test/resources/policies/attendance.pdf");
        Assumptions.assumeTrue(pdf.exists(), "fixture attendance.pdf not present");
        result = new VectorTableExtractionService().extract(pdf);
    }

    private static List<VectorTableExtractionService.Table> all() {
        List<VectorTableExtractionService.Table> out = new ArrayList<>();
        result.tablesByPage().values().forEach(out::addAll);
        return out;
    }

    @Test
    void findsThreeTablesOnPagesOneToThree() {
        assertEquals(3, all().size());
        assertEquals(List.of(1, 2, 3), List.copyOf(result.tablesByPage().keySet()));
    }

    @Test
    void everyTableKeepsAllNineteenGradeRowsInOrder() {
        for (var t : all()) {
            String[][] g = t.grid();
            assertEquals(20, t.rows(), t.id());                 // header + 19 grades
            List<String> ids = new ArrayList<>();
            for (int r = 1; r < g.length; r++) ids.add(g[r][0]);
            assertEquals(GRADES, ids, t.id());
        }
    }

    @Test
    void emptyCellsArePreservedAndValuesStayInTheirColumns() {
        String[][] g = all().get(0).grid();
        assertEquals(11, g[0].length);
        assertEquals("Ops", g[0][1]);
        assertEquals("Admin", g[0][5]);
        assertEquals("W1", g[1][0]);
        assertEquals("Exec", g[1][1]);
        assertEquals("", g[1][2]);                              // Quality: empty
        assertEquals("Peon", g[1][5]);
        assertEquals("", g[1][6]);                              // HR: empty
    }

    @Test
    void reportingTimeTableKeepsGraceAndHalfDayValues() {
        String[][] g = all().get(2).grid();
        assertEquals("10 Minutes", g[1][2]);
        assertEquals("Over 30 Minute", g[1][3]);
        assertEquals("same", g[2][4].toLowerCase());            // source word kept as written
        assertEquals("Flexible", g[19][2]);                     // L5
    }

    @Test
    void renderedRowStatesEmptyColumnsExplicitly() {
        var t = all().get(0);
        List<String> issues = new ArrayList<>();
        List<String> lines = new VectorTableExtractionService().render(t, "Test", issues);
        assertEquals("[Table: Test]", lines.get(0));
        assertTrue(lines.get(1).startsWith("[Table columns: Band/Grid | Ops | Quality"));
        String w1 = lines.get(2);
        assertTrue(w1.startsWith("W1 | Ops: Exec"), w1);
        assertTrue(w1.contains("Admin: Peon"), w1);
        assertTrue(w1.endsWith("(all other columns empty)"), w1);
        assertTrue(issues.isEmpty(), issues.toString());
    }

    @Test
    void cleanBorderedTablesProduceNoStructuralIssues() {
        for (var t : all()) assertTrue(t.issues().isEmpty(), t.id() + " " + t.issues());
    }
}
