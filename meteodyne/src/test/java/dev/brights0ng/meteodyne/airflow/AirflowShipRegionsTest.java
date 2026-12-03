// Written by Claude (M9b).
package dev.brights0ng.meteodyne.airflow;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.brights0ng.greedyfluids.grid.CellType;
import dev.brights0ng.greedyfluids.grid.Material;
import dev.brights0ng.meteodyne.airflow.AirflowCells.Cell;
import dev.brights0ng.meteodyne.airflow.AirflowCells.Kind;
import org.junit.jupiter.api.Test;

/** GreedyFluids M9b: a ship's region: its box, its wind, its OUTSIDE cells and a rebuild from its own save. */
class AirflowShipRegionsTest {

    private static final Cell AIR = new Cell(Kind.AIR, null);
    private static final Cell STONE = new Cell(Kind.SOLID, Material.STONE);
    private static final AirflowCells.Table TABLE = new AirflowCells.Table(1, new Cell[] {AIR, STONE});
    private static final double BACKGROUND = 10;

    @Test
    void theBoxIsTheBoundsGrownByOneInWholeSections() {
        assertArrayEquals(new int[] {-16, 48, -16, 32, 32, 32}, AirflowShipCells.box(new int[] {-8, 60, -5, 8, 64, 5}));
        assertArrayEquals(new int[] {0, 0, 0, 16, 16, 16}, AirflowShipCells.box(new int[] {1, 1, 1, 14, 14, 14}));
        assertArrayEquals(new int[] {-16, -16, -16, 32, 32, 32}, AirflowShipCells.box(new int[] {0, 0, 0, 14, 14, 14}),
                "a block on a section's low face: the grown cell is in the section below");
        assertArrayEquals(new int[] {0, 0, 0, 32, 32, 32}, AirflowShipCells.box(new int[] {1, 1, 1, 15, 15, 15}),
                "and on its high face, the one above");
        assertFalse(AirflowShipCells.tooBig(new int[] {0, 0, 0, 64, 32, 64}));
        assertTrue(AirflowShipCells.tooBig(new int[] {0, 0, 0, 80, 32, 16}), "S4's 80-long hull is part d's");
        assertTrue(AirflowShipCells.tooBig(new int[] {0, 0, 0, 16, 48, 16}));
    }

    @Test
    void theWindIsScaledToTheCapNotClipped() {
        assertArrayEquals(new double[] {8, 0}, AirflowShipCells.capWind(12, 0, 8), 1e-12);
        assertArrayEquals(new double[] {3, 4}, AirflowShipCells.capWind(3, 4, 8), 1e-12, "under the cap");
        double[] w = AirflowShipCells.capWind(-9, 12, 8); // 15 m/s
        assertEquals(8, Math.hypot(w[0], w[1]), 1e-12);
        assertEquals(-9 / 12.0, w[0] / w[1], 1e-12, "the direction kept");
        assertArrayEquals(new double[] {0, 0}, AirflowShipCells.capWind(5, 5, 0), 1e-12);
    }

    @Test
    void aSaveIsLaidOverAMovedBoxBySection() {
        AirflowSaved.Section a = new AirflowSaved.Section(1, new int[0], new float[0]);
        AirflowSaved.Section b = new AirflowSaved.Section(2, new int[0], new float[0]);
        // A save of 2 sections along x at x 0 and 16, over a box grown to start at x -16 with 3 along x
        AirflowSaved.Tile t = new AirflowSaved.Tile(0, 0, 0, 2, 1, 1, new AirflowSaved.Section[] {a, b});
        AirflowSaved.Section[] over = AirflowShipCells.savedOver(t, new int[] {-16, 0, 0, 48, 16, 16});
        assertNull(over[0]);
        assertSame(a, over[1]);
        assertSame(b, over[2]);
        assertNull(AirflowShipCells.savedOver(t, new int[] {64, 0, 0, 16, 16, 16}), "none of it overlaps");
    }

    /**
     * A 16³ box: a stone deck at y 4 over x, z 2..13, a closed stone cabin on it (walls x, z 4..9, y 5..7, roof y 8)
     * with a heater block at (6, 5, 6) inside, and a second heater block out on the deck at (11, 5, 11).
     */
    private static AirflowSections.Codes ship() {
        byte[] cells = new byte[AirflowSections.SECTION_CELLS];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    boolean deck = y == 4 && x >= 2 && x <= 13 && z >= 2 && z <= 13;
                    boolean cabin = x >= 4 && x <= 9 && z >= 4 && z <= 9 && y >= 5 && y <= 8;
                    boolean inside = x >= 5 && x <= 8 && z >= 5 && z <= 8 && y >= 5 && y <= 7;
                    boolean heater = x == 6 && y == 5 && z == 6 || x == 11 && y == 5 && z == 11;
                    if (deck || cabin && !inside || heater) {
                        cells[AirflowSections.Codes.index(x, y, z)] = 1;
                    }
                }
            }
        }
        return new AirflowSections.Codes(0, 1, AirflowCells.AIR, cells);
    }

    private static final int[] BOX = {0, 0, 0, 16, 16, 16};
    private static final int[] BOUNDS = {2, 4, 2, 13, 8, 13};

    private static int cell(int x, int y, int z) {
        return (y * 16 + z) * 16 + x;
    }

    private static AirflowRegionModel build(boolean[] mask, AirflowSaved.Section[] saved, long now) {
        return AirflowRegionModel.build(new AirflowRegionModel.Spec(0, 0, 0, 16, 16, 16,
                new AirflowSections.Codes[] {ship()}, TABLE, BACKGROUND, 4, 0,
                new int[] {cell(6, 5, 6), cell(11, 5, 11)}, new double[] {1500, 1500}, null, saved, now, null, null,
                AirflowRegionModel.DEFAULT_KAPPA, 2, 0, 1, mask));
    }

    @Test
    void theDeckAirIsOutsideAndTheCabinIsSimulated() {
        boolean[] mask = AirflowShipCells.outside(BOX, BOUNDS, new AirflowSections.Codes[] {ship()}, TABLE);
        assertTrue(mask[cell(11, 6, 11)], "over the deck");
        assertTrue(mask[cell(1, 5, 1)], "beyond the bounds");
        assertTrue(mask[cell(8, 2, 8)], "under the hull, beyond the bounds");
        assertFalse(mask[cell(6, 6, 7)], "the cabin");
        assertFalse(mask[cell(2, 4, 2)], "the deck itself");
        AirflowRegionModel m = build(mask, null, 0);
        var grid = m.region().grid();
        assertEquals(CellType.OUTSIDE, grid.type(11, 6, 11));
        assertEquals(CellType.AIR, grid.type(6, 6, 7));
        assertEquals(CellType.SOLID, grid.type(2, 4, 2));
    }

    @Test
    void aShipRegionRunsWarmsItsCabinAndComesBackFromItsSave() {
        boolean[] mask = AirflowShipCells.outside(BOX, BOUNDS, new AirflowSections.Codes[] {ship()}, TABLE);
        AirflowRegionModel m = build(mask, null, 0);
        for (int i = 0; i < 60; i++) {
            m.step();
        }
        assertTrue(m.healthy(), m.problem());
        assertEquals(0, m.desyncs());
        double cabin = m.region().sampleT(6.5, 6.5, 7.5);
        assertTrue(cabin > BACKGROUND + 0.5, "the cabin's heater warms it: " + cabin);
        assertEquals(1500, m.appliedSources().values().stream().mapToDouble(Double::doubleValue).sum(), 1e-9,
                "the deck heater has only OUTSIDE air beside it: it heats nothing");

        // Rebuilt from its own save (an edit changed its OUTSIDE set): its heat kept
        AirflowSaved.Tile tile = m.save(500);
        AirflowSaved.Section[] over = AirflowShipCells.savedOver(tile, BOX);
        AirflowRegionModel back = build(mask, over, 500);
        assertTrue(back.restored());
        assertTrue(back.region().sampleT(6.5, 6.5, 7.5) > BACKGROUND + 0.5 * (cabin - BACKGROUND),
                "the cabin comes back warm");
        for (int i = 0; i < 10; i++) {
            back.step();
        }
        assertTrue(back.healthy(), back.problem());
    }
}
