package dev.brights0ng.meteodyne.wind;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Gusts: the right size of variation, carried downwind, smooth, the same for everyone, never a reversal. */
class GustFieldTest {

    private static final long SEED = 12345L;

    private static double[] at(double mx, double mz, double x, double z, double s) {
        double[] out = new double[3];
        GustField.at(SEED, 0.6, mx, mz, x, z, s, out);
        return out;
    }

    @Test
    void calmAirHasNoGusts() {
        double[] g = at(0, 0, 10, 10, 100);
        assertEquals(0, g[0]);
        assertEquals(0, g[1]);
        double[] off = new double[3];
        GustField.at(SEED, 0, 8, 0, 10, 10, 100, off);
        assertEquals(0, off[0], "intensity 0 turns them off");
    }

    @Test
    void sameInputsSameGust() {
        double[] a = at(8, 3, 1234.5, -987.25, 4567.8);
        double[] b = at(8, 3, 1234.5, -987.25, 4567.8);
        assertEquals(a[0], b[0]);
        assertEquals(a[1], b[1]);
    }

    @Test
    void alongWindSpreadIsIntensityTimesMeanSpeed() {
        double mean = 10, sum = 0, sq = 0, cross = 0;
        int n = 0;
        for (int i = 0; i < 200; i++) {
            for (int k = 0; k < 50; k++) {
                double[] g = at(mean, 0, i * 13.7, k * 29.3, 1000 + i * 7.1 + k * 3.3);
                sum += g[0];
                sq += g[0] * g[0];
                cross += g[1] * g[1];
                n++;
            }
        }
        double m = sum / n;
        double sd = Math.sqrt(sq / n - m * m);
        assertEquals(0.6 * mean, sd, 0.6 * mean * 0.25, "along-wind sd about intensity x mean");
        double csd = Math.sqrt(cross / n);
        assertTrue(csd < sd, "cross-wind gusts are weaker");
        assertTrue(csd > 0.3 * sd, "but there");
    }

    @Test
    void neverBlowsBackward() {
        for (int i = 0; i < 5000; i++) {
            double[] g = at(6, 0, i * 3.1, i * 1.7, i * 0.9);
            assertTrue(6 + g[0] >= 6 * 0.2 - 1e-9, "the along-wind total keeps a fifth of the mean");
        }
    }

    @Test
    void patternRidesTheWind() {
        // Within one anchor period a short step later, the gust a wind-step downwind matches better than the one in place.
        double mx = 8;
        double moved = 0, still = 0;
        for (int i = 0; i < 400; i++) {
            double x = i * 17.3, z = i * 5.9, s = 10_000 + i * 11.0;
            double[] now = at(mx, 0, x, z, s);
            double[] later = at(mx, 0, x + mx * 1.0, z, s + 1.0);
            double[] same = at(mx, 0, x, z, s + 1.0);
            moved += Math.abs(now[0] - later[0]);
            still += Math.abs(now[0] - same[0]);
        }
        assertTrue(moved < still * 0.6, "frozen turbulence: moved " + moved + " vs in place " + still);
    }

    @Test
    void smoothInSpaceAndTime() {
        for (int i = 0; i < 500; i++) {
            double x = i * 7.7, s = 500 + i * 2.3;
            double[] a = at(8, 2, x, 0, s);
            double[] b = at(8, 2, x + 0.25, 0, s);
            double[] c = at(8, 2, x, 0, s + 0.05);
            assertTrue(Math.abs(a[0] - b[0]) < 2.0, "a quarter block over changes little");
            assertTrue(Math.abs(a[0] - c[0]) < 2.0, "a tick later changes little");
        }
    }
}
