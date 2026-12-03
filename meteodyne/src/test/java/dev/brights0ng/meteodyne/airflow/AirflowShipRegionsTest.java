// Written by Claude (M9b). Edited by Claude: a big ship's tiles, slices, cut faces and grouping (M9d).
package dev.brights0ng.meteodyne.airflow;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import dev.brights0ng.greedyfluids.grid.CellGrid3D.Boundary;
import dev.brights0ng.greedyfluids.grid.CellGrid3D.FaceBoundary;
import dev.brights0ng.greedyfluids.grid.CellGrid3D.Side;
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

    // ---- big ships (M9d) ----

    @Test
    void aBigBoxIsCutOnTheWorldsTileGrid() {
        // S4's box: x [-48, 64), y [112, 144), z [-16, 32); the build height from -64
        List<int[]> t = AirflowShipCells.tiles(new int[] {-48, 112, -16, 112, 32, 48}, -64, 320);
        assertEquals(8, t.size());
        assertArrayEquals(new int[] {-48, 112, -16, 48, 16, 16}, t.get(0));
        assertArrayEquals(new int[] {0, 112, -16, 64, 16, 16}, t.get(1));
        assertArrayEquals(new int[] {0, 128, 0, 64, 16, 32}, t.get(7));
        assertEquals(1, AirflowShipCells.tiles(new int[] {0, 0, 0, 64, 32, 64}, -64, 320).size(),
                "a box on the grid is one tile");
        assertEquals(2, AirflowShipCells.tiles(new int[] {0, 16, 0, 16, 32, 16}, 0, 256).size(),
                "the vertical bands start at the floor");
    }

    /** A 32×16×16 ship box: OUTSIDE but for a room x 4..27, y 2..8, z 2..8, and one OUTSIDE cell at (16, 5, 5). */
    private static final int[] W = {0, 0, 0, 32, 16, 16};

    private static boolean[] roomMask() {
        boolean[] m = new boolean[32 * 16 * 16];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 32; x++) {
                    boolean room = x >= 4 && x <= 27 && y >= 2 && y <= 8 && z >= 2 && z <= 8;
                    m[(y * 16 + z) * 32 + x] = !room || x == 16 && y == 5 && z == 5;
                }
            }
        }
        return m;
    }

    private static boolean[] not(boolean[] m) {
        boolean[] out = new boolean[m.length];
        for (int i = 0; i < m.length; i++) {
            out[i] = !m[i];
        }
        return out;
    }

    @Test
    void aSliceIsItsTilesPartOfTheWholeBox() {
        boolean[] m = roomMask();
        boolean[] east = AirflowShipCells.slice(m, W, new int[] {16, 0, 0, 16, 16, 16});
        assertEquals(16 * 16 * 16, east.length);
        assertTrue(east[(5 * 16 + 5) * 16], "(16, 5, 5) is the east tile's (0, 5, 5)");
        assertFalse(east[(5 * 16 + 5) * 16 + 1]);
        assertTrue(east[(5 * 16 + 5) * 16 + 12], "x 28: past the room");
        assertTrue(AirflowShipCells.any(not(m), W, new int[] {16, 0, 0, 16, 16, 16}));
        assertFalse(AirflowShipCells.any(not(m), W, new int[] {0, 0, 0, 2, 16, 16}), "x 0..1: no room");
    }

    @Test
    void aCutFaceIsExchangeBetweenSimulatedAirAndOpenAgainstOutside() {
        boolean[] m = roomMask();
        List<FaceBoundary> west = AirflowShipCells.cutFaces(m, W, new int[] {0, 0, 0, 16, 16, 16});
        long exchange = west.stream().filter(f -> f.boundary() == Boundary.EXCHANGE).count();
        long open = west.stream().filter(f -> f.boundary() == Boundary.OPEN).count();
        assertEquals(48, exchange, "the room's 7×7 cut but the cell across from OUTSIDE");
        assertEquals(1, open);
        assertTrue(west.stream().allMatch(f -> f.side() == Side.EAST && f.x() == 15),
                "only the cut side: the rest is the ship's own boundary");
        FaceBoundary o = west.stream().filter(f -> f.boundary() == Boundary.OPEN).findFirst().orElseThrow();
        assertEquals(5, o.y());
        assertEquals(5, o.z());
        List<FaceBoundary> east = AirflowShipCells.cutFaces(m, W, new int[] {16, 0, 0, 16, 16, 16});
        assertEquals(48, east.stream().filter(f -> f.boundary() == Boundary.EXCHANGE).count(),
                "the east side the same, but (16, 5, 5) is OUTSIDE and needs none");
        assertTrue(east.stream().noneMatch(f -> f.boundary() == Boundary.OPEN));
        assertTrue(AirflowShipCells.cutFaces(m, W, W).isEmpty(), "uncut, none");
    }

    @Test
    void tilesLinkedThroughSimulatedAirGroupUnderLinked() {
        boolean[] m = roomMask();
        boolean[] sim = not(m);
        List<int[]> tiles = List.of(new int[] {0, 0, 0, 16, 16, 16}, new int[] {16, 0, 0, 16, 16, 16});
        boolean[] kept = {true, true};
        assertEquals(2, AirflowShipCells.group(tiles, kept, sim, W, AirflowMerge.Mode.OFF).size());
        List<int[]> linked = AirflowShipCells.group(tiles, kept, sim, W, AirflowMerge.Mode.LINKED);
        assertEquals(1, linked.size());
        assertArrayEquals(W, linked.get(0));
        // A wall at the cut: no simulated pairs across it
        boolean[] walled = sim.clone();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                walled[(y * 16 + z) * 32 + 16] = false;
            }
        }
        assertEquals(2, AirflowShipCells.group(tiles, kept, walled, W, AirflowMerge.Mode.LINKED).size());
        assertEquals(1, AirflowShipCells.group(tiles, kept, walled, W, AirflowMerge.Mode.ADJACENT).size());
        List<int[]> one = AirflowShipCells.group(tiles, new boolean[] {false, true}, sim, W,
                AirflowMerge.Mode.LINKED);
        assertEquals(1, one.size(), "a tile with no simulated air doesn't run");
        assertArrayEquals(tiles.get(1), one.get(0));
    }

    @Test
    void touchingIsFaceToFace() {
        int[] a = {0, 0, 0, 16, 16, 16};
        assertTrue(AirflowShipCells.touches(a, new int[] {16, 0, 0, 16, 16, 16}, Side.EAST));
        assertFalse(AirflowShipCells.touches(a, new int[] {16, 0, 0, 16, 16, 16}, Side.WEST));
        assertTrue(AirflowShipCells.touches(a, new int[] {-32, 8, 0, 32, 16, 16}, Side.WEST));
        assertFalse(AirflowShipCells.touches(a, new int[] {16, 16, 0, 16, 16, 16}, Side.EAST), "only an edge");
    }
}
