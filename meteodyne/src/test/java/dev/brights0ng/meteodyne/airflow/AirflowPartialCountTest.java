// Written by Claude (GreedyFluids M9a).
package dev.brights0ng.meteodyne.airflow;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.brights0ng.meteodyne.airflow.AirflowPartialCount.Entry;
import dev.brights0ng.meteodyne.airflow.AirflowPartialCount.Face;
import dev.brights0ng.meteodyne.airflow.AirflowPartialCount.Tally;

/** GreedyFluids M9a d2: partial blocks at an air/solid face, tallied by block and by result. */
class AirflowPartialCountTest {

    private static final int AIR = 0, STONE = 1, SLAB = 2, PANE = 3, DOOR = 4;
    private static final List<Entry> PALETTE = List.of(
            new Entry("minecraft:air", false, Face.AIR, "", null),
            new Entry("minecraft:stone", false, Face.SOLID, "", null),
            new Entry("minecraft:oak_slab", true, Face.SOLID, "SOLID (shape)", "BOTTOM_HALF"),
            new Entry("minecraft:glass_pane", true, Face.AIR, "AIR (shape)", "THIN"),
            new Entry("minecraft:oak_door", false, Face.OTHER, "", null));

    private static Tally count(int nx, int ny, int nz, int[] cells) {
        return AirflowPartialCount.count(nx, ny, nz, i -> cells[i], PALETTE);
    }

    @Test
    void aPartialBlockBetweenAirAndASolidCounts() {
        // A row along x: stone, slab, air
        Tally t = count(3, 1, 1, new int[] {STONE, SLAB, AIR});
        assertEquals(3, t.cells());
        assertEquals(1, t.partials());
        assertEquals(1, t.atBoth());
        assertEquals(1, t.byBlock().get("minecraft:oak_slab").atBoth());
        assertArrayEquals(new long[] {1, 1}, t.byResult().get("SOLID (shape)"));
        assertTrue(t.byBlock().get("minecraft:oak_slab").others().contains("BOTTOM_HALF"));
    }

    @Test
    void onlyAirOrOnlySolidAroundItDoesNot() {
        Tally air = count(3, 1, 1, new int[] {AIR, SLAB, AIR});
        assertEquals(1, air.partials());
        assertEquals(0, air.atBoth());
        Tally solid = count(3, 1, 1, new int[] {STONE, SLAB, STONE});
        assertEquals(0, solid.atBoth());
        assertArrayEquals(new long[] {1, 0}, solid.byResult().get("SOLID (shape)"));
    }

    @Test
    void neighboursAreTheSixFacesAndDoorsAndPartialsCountByTheirCode() {
        // 3 x 3 x 1, a pane in the middle: stone only on a diagonal does not count; a door is neither
        int[] diagonal = {
                STONE, AIR, AIR,
                AIR, PANE, AIR,
                AIR, AIR, AIR};
        assertEquals(0, count(3, 3, 1, diagonal).atBoth());
        int[] door = {
                AIR, DOOR, AIR,
                AIR, PANE, AIR,
                AIR, AIR, AIR};
        assertEquals(0, count(3, 3, 1, door).atBoth());
        // A slab (solid by its code) beside the pane, with air on its other faces: the pane counts; the slab has air
        // (the pane is air by its code) and no solid, so it does not
        int[] slab = {
                AIR, AIR, AIR,
                AIR, PANE, SLAB,
                AIR, AIR, AIR};
        Tally t = count(3, 3, 1, slab);
        assertEquals(2, t.partials());
        assertEquals(1, t.atBoth());
        assertEquals(1, t.byBlock().get("minecraft:glass_pane").atBoth());
        assertEquals(0, t.byBlock().get("minecraft:oak_slab").atBoth());
    }

    @Test
    void verticalNeighboursCountAndTheBoxEdgeIsNeither() {
        // 1 x 3 x 1 column: stone under a slab under air
        assertEquals(1, count(1, 3, 1, new int[] {STONE, SLAB, AIR}).atBoth());
        // A slab on the box's edge with only air inside: nothing outside counts
        assertEquals(0, count(2, 1, 1, new int[] {SLAB, AIR}).atBoth());
    }

    @Test
    void talliesAddUpAndTheReportRanksByCellsAtAFace() {
        Tally a = count(3, 1, 1, new int[] {STONE, SLAB, AIR});
        Tally b = count(5, 1, 1, new int[] {STONE, PANE, AIR, PANE, STONE});
        a.addAll(b);
        assertEquals(8, a.cells());
        assertEquals(3, a.partials());
        assertEquals(3, a.atBoth());
        assertEquals("minecraft:glass_pane", a.top().get(0).getKey());
        List<String> report = a.report("test", 1);
        assertTrue(report.get(0).contains("test"));
        assertTrue(report.stream().anyMatch(l -> l.startsWith("minecraft:glass_pane | 2 | 2 | AIR (shape) 2/2")), report.toString());
        assertTrue(report.stream().anyMatch(l -> l.equals("(1 more blocks)")), report.toString());
    }
}
