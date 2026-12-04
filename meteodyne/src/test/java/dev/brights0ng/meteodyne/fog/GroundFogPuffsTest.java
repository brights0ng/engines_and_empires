package dev.brights0ng.meteodyne.fog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Ground fog's sprite layout: in the fog, under its top, off the hills, steady as the camera moves. */
public class GroundFogPuffsTest {

    /** A valley along x = 0 (ground 64), rising 1 block per 2 to either side. */
    static final GroundFogPuffs.Ground VALLEY = (x, z) -> 64 + Math.abs(x) / 2.0;

    @Test
    void puffsFillTheValleyAndStayUnderTheTop() {
        List<GroundFogPuffs.Puff> puffs = GroundFogPuffs.around(0, 0, 0, 1, 84, VALLEY);
        assertTrue(puffs.size() > 50, "a valley full: " + puffs.size());
        for (GroundFogPuffs.Puff p : puffs) {
            assertTrue(p.y() < 84, "under the top: " + p);
            assertTrue(Math.abs(p.x()) < 40 + 2, "none on ground at or above the top: " + p);
            assertTrue(p.alpha() > 0 && p.alpha() <= 1);
        }
        assertTrue(puffs.size() <= GroundFogPuffs.MAX);
    }

    @Test
    void noFogNoPuffs() {
        assertEquals(0, GroundFogPuffs.around(0, 0, 0, 0, 84, VALLEY).size());
        assertEquals(0, GroundFogPuffs.around(0, 0, 0, 1, 60, VALLEY).size(), "top under the ground");
        assertEquals(0, GroundFogPuffs.around(0, 0, 0, 1, 84, (x, z) -> Double.NaN).size(), "unloaded");
    }

    @Test
    void puffsAreAnchoredToTheWorld() {
        List<GroundFogPuffs.Puff> a = GroundFogPuffs.around(0, 0, 100, 1, 84, VALLEY);
        List<GroundFogPuffs.Puff> b = GroundFogPuffs.around(3, 0, 100, 1, 84, VALLEY);
        long shared = a.stream().filter(b::contains).count();
        assertTrue(shared > a.size() * 0.8, "moving the camera a little keeps most puffs where they were");
    }

    @Test
    void thinFogIsFainter() {
        double thick = GroundFogPuffs.around(0, 0, 0, 1, 84, VALLEY).stream().mapToDouble(GroundFogPuffs.Puff::alpha)
                .sum();
        double thin = GroundFogPuffs.around(0, 0, 0, 0.2, 84, VALLEY).stream().mapToDouble(GroundFogPuffs.Puff::alpha)
                .sum();
        assertTrue(thin < thick * 0.4, thin + " vs " + thick);
    }
}
