package dev.brights0ng.meteodyne.rain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** How gusts bend a streak: pinned where it lands, upwind further up, newest gust at the top, capped. */
class GustBendTest {

    private static RainColumn column(double ground) {
        RainColumn c = RainColumn.first(0.6, Precip.RAIN, ground, 0);
        c.x = 0.5;
        c.z = 0.5;
        return c;
    }

    @Test
    void steadyGustLeansUpwindAboveThePinnedLanding() {
        GustBend g = new GustBend();
        g.update((x, z, s, out) -> {
            out[0] = 3;
            out[1] = 0;
            out[2] = 1;
        }, 0, 0, 24, 100, true, false);
        RainColumn c = column(64);
        g.bend(c, Precip.RAIN, 6, 0.5, 0.5, 0, 0);
        double[] b = new double[2];
        c.bend.at(64, 1, b);
        assertEquals(0, b[0], 1e-9, "pinned where it lands");
        c.bend.at(64 + 10, 1, b);
        assertEquals(-10 * 0.5, b[0], 1e-4, "3 m/s on rain falling at 6 m/s: half a block upwind per block up");
        c.bend.at(64 + 100, 1, b);
        assertEquals(-100 * 0.5, b[0], 1e-3, "above the nodes the top lean carries on");
        assertEquals(0, b[1], 1e-9);
    }

    @Test
    void gustEntersAtTheTop() {
        GustBend g = new GustBend();
        // A gust that started 2 s ago: only rain that passed the top since then has it.
        g.update((x, z, s, out) -> {
            out[0] = s > 98 ? 4 : 0;
            out[1] = 0;
            out[2] = 0;
        }, 0, 0, 24, 100, true, false);
        RainColumn c = column(0);
        g.bend(c, Precip.RAIN, Precip.RAIN.fallMps(0.6), 0.5, 0.5, 0, 0);
        double[] lo = new double[2], hi = new double[2];
        c.bend.at(4, 1, lo);
        assertEquals(0, lo[0], 1e-9, "the bottom hasn't felt it yet");
        c.bend.at(GustBend.HEIGHT + 4, 1, hi);
        assertTrue(hi[0] < -1, "the top has");
    }

    @Test
    void leanIsCappedAndOutflowAdds() {
        GustBend g = new GustBend();
        g.update((x, z, s, out) -> out[0] = out[1] = out[2] = 0, 0, 0, 24, 100, true, true);
        RainColumn c = column(0);
        g.bend(c, Precip.RAIN, 6, 0.5, 0.5, 600, 0);
        double[] b = new double[2];
        c.bend.at(10, 1, b);
        assertEquals(-10 * GustBend.MAX_RAIN, b[0], 1e-4, "a gale can't lay it flat");
    }

    @Test
    void sheetsThickenAndThinWithinBounds() {
        assertEquals(1, GustBend.density(0), 1e-9);
        assertTrue(GustBend.density(2) > 1.5);
        assertTrue(GustBend.density(-2.5) >= 0.4);
        assertTrue(GustBend.opacity(3) <= 1.4);
    }
}
