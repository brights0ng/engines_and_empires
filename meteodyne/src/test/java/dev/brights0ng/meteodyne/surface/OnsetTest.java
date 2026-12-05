package dev.brights0ng.meteodyne.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Nothing lands before it has had time to fall (2026-12-05). */
class OnsetTest {

    @Test
    void countsFromTheFirstVisitWithPrecipitation() {
        Onset o = new Onset();
        assertEquals(-1, o.observe(1, false, 0), "dry");
        assertEquals(0, o.observe(1, true, 100));
        assertEquals(150, o.observe(1, true, 250));
        assertEquals(300, o.observe(1, true, 400));
        assertEquals(320, o.observe(1, false, 420), "a dry visit on a patchy edge keeps the clock");
    }

    @Test
    void forgetsAfterAWhileWithoutAny() {
        Onset o = new Onset();
        o.observe(1, true, 0);
        o.observe(1, true, 100);
        assertEquals(0, o.observe(1, true, 100 + Onset.RESET + 1), "starts again");
        assertEquals(-1, o.observe(2, false, 50), "other chunks are their own");
    }

    @Test
    void arrivesAfterTheFallTime() {
        // Snow from 90 blocks up at 1.2 m/s: 75 s.
        assertFalse(Onset.arrived(-1, 0));
        assertTrue(Onset.arrived(0, 0));
        assertFalse(Onset.arrived(74 * 20, 75));
        assertTrue(Onset.arrived(75 * 20, 75));
    }
}
