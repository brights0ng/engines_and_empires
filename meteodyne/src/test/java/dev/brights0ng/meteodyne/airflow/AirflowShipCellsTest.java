// Written by Claude (M9b).
package dev.brights0ng.meteodyne.airflow;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** GreedyFluids M9b: which air of a ship's region is OUTSIDE (decisions 13 and 14). */
class AirflowShipCellsTest {

    /** A box of cells, all AIR to start, y up. */
    private static final class Grid {
        final int nx, ny, nz;
        final byte[] kinds;
        boolean[] out;

        Grid(int nx, int ny, int nz) {
            this.nx = nx;
            this.ny = ny;
            this.nz = nz;
            this.kinds = new byte[nx * ny * nz];
        }

        Grid fill(int x0, int y0, int z0, int x1, int y1, int z1, byte kind) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    for (int x = x0; x <= x1; x++) {
                        kinds[(y * nz + z) * nx + x] = kind;
                    }
                }
            }
            return this;
        }

        /** The walls of a ring around x0..x1, z0..z1 (inclusive, the ring itself) over y0..y1. */
        Grid ring(int x0, int y0, int z0, int x1, int y1, int z1, byte kind) {
            fill(x0, y0, z0, x1, y1, z0, kind);
            fill(x0, y0, z1, x1, y1, z1, kind);
            fill(x0, y0, z0, x0, y1, z1, kind);
            fill(x1, y0, z0, x1, y1, z1, kind);
            return this;
        }

        Grid set(int x, int y, int z, byte kind) {
            return fill(x, y, z, x, y, z, kind);
        }

        Grid run(int... bounds) {
            out = AirflowShipCells.outside(nx, ny, nz, kinds, bounds);
            return this;
        }

        boolean outside(int x, int y, int z) {
            return out[(y * nz + z) * nx + x];
        }
    }

    private static final byte S = AirflowShipCells.SOLID, A = AirflowShipCells.AIR, D = AirflowShipCells.DOOR;

    @Test
    void anOpenDeckWithFenceRailsIsOutside() {
        // A deck at y 1; fence rails at y 2 are air to the airflow but blocks of the ship, so the bounds reach y 2
        Grid g = new Grid(9, 4, 9).fill(1, 1, 1, 7, 1, 7, S).run(1, 1, 1, 7, 2, 7);
        for (int z = 1; z <= 7; z++) {
            for (int x = 1; x <= 7; x++) {
                assertTrue(g.outside(x, 2, z), "deck air at " + x + ", 2, " + z);
                assertFalse(g.outside(x, 1, z), "the deck itself");
            }
        }
        assertTrue(g.outside(0, 1, 0), "outside the bounds");
        assertTrue(g.outside(4, 3, 4), "over the bounds");
    }

    @Test
    void aCabinDoorwayOntoTheDeckGetsAnOpenFaceToIt() {
        // Deck y 1; a cabin with walls x 2..6, z 2..6, y 2..4 and a roof at y 5; a doorway at x 6, z 4, y 2..3
        Grid g = new Grid(11, 7, 9).fill(1, 1, 1, 9, 1, 7, S).ring(2, 2, 2, 6, 4, 6, S).fill(2, 5, 2, 6, 5, 6, S)
                .fill(6, 2, 4, 6, 3, 4, A).run(1, 1, 1, 9, 5, 7);
        assertFalse(g.outside(6, 2, 4), "the doorway is roofed (the wall over it): simulated");
        assertFalse(g.outside(6, 3, 4), "the doorway's top");
        assertTrue(g.outside(7, 2, 4), "the deck beside the doorway is OUTSIDE: an open face");
        assertTrue(g.outside(7, 3, 4), "and above it");
        assertFalse(g.outside(4, 3, 4), "the cabin is simulated");
    }

    @Test
    void underASmallOpenHatchOnlyTheHoleIsOutside() {
        // A closed room (floor y 1, walls y 2..4, roof y 5) with a 1x1 hole in its roof
        Grid g = new Grid(9, 7, 9).fill(1, 1, 1, 7, 1, 7, S).ring(1, 2, 1, 7, 4, 7, S).fill(1, 5, 1, 7, 5, 7, S)
                .set(4, 5, 4, A).run(1, 1, 1, 7, 5, 7);
        assertTrue(g.outside(4, 5, 4), "the hatch hole");
        assertFalse(g.outside(4, 4, 4), "right under the hole: simulated (it opens into the room)");
        assertFalse(g.outside(3, 4, 4), "beside it");
        assertFalse(g.outside(4, 2, 4), "the room's floor air");
    }

    @Test
    void aWalledOpenToppedWellIsOutsideToItsFloor() {
        Grid g = new Grid(7, 7, 7).fill(1, 1, 1, 5, 1, 5, S).ring(1, 2, 1, 5, 5, 5, S).run(1, 1, 1, 5, 5, 5);
        for (int y = 2; y <= 5; y++) {
            for (int z = 2; z <= 4; z++) {
                for (int x = 2; x <= 4; x++) {
                    assertTrue(g.outside(x, y, z), "well air at " + x + ", " + y + ", " + z);
                }
            }
        }
    }

    @Test
    void aSolidBulwarkDeckWithNoDoorwayOntoItIsOutside() {
        // Deck y 1, a solid bulwark ring at y 2 around it, a closed cabin (roof y 3) with air inside and no doorway
        Grid g = new Grid(11, 5, 11).fill(1, 1, 1, 9, 1, 9, S).ring(1, 2, 1, 9, 2, 9, S).ring(4, 2, 4, 6, 2, 6, S)
                .fill(4, 3, 4, 6, 3, 6, S).run(1, 1, 1, 9, 3, 9);
        assertTrue(g.outside(3, 2, 3), "deck air inside the bulwark");
        assertTrue(g.outside(8, 2, 8), "by the bulwark");
        assertFalse(g.outside(5, 2, 5), "the closed cabin's air");
    }

    @Test
    void airUnderAHullOverhangIsSimulated() {
        // An upper deck at y 4 over x 1..7; the hull below it only x 3..5
        Grid g = new Grid(9, 6, 5).fill(1, 4, 1, 7, 4, 3, S).fill(3, 1, 1, 5, 3, 3, S).run(1, 1, 1, 7, 4, 3);
        assertFalse(g.outside(1, 3, 2), "under the overhang");
        assertFalse(g.outside(1, 1, 2), "low under the overhang");
        assertFalse(g.outside(6, 2, 2), "the other side");
        assertTrue(g.outside(0, 2, 2), "beyond the bounds");
    }

    @Test
    void doorsAreNeverOutsideAndRoofWhatIsBelowThem() {
        // A shut trapdoor (door) in a deck hole over a hold: the door is fluid, never OUTSIDE, and roofs the hold
        Grid g = new Grid(7, 6, 7).fill(1, 1, 1, 5, 1, 5, S).ring(1, 2, 1, 5, 3, 5, S).fill(1, 4, 1, 5, 4, 5, S)
                .set(3, 4, 3, D).run(1, 1, 1, 5, 5, 5);
        assertFalse(g.outside(3, 4, 3), "the hatch door");
        assertFalse(g.outside(3, 3, 3), "under it");
        assertTrue(g.outside(3, 5, 3), "deck air over it");
    }
}
