package dev.brights0ng.meteodyne.cloud.client;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** {@link CloudColours#groundFog}: ground fog lit like the clouds through the day (Bright, 2026-12-04). */
class GroundFogColourTest {

    private static double[] at(double h) {
        return CloudColours.groundFog(h, CloudLight.strengthForHeight(h));
    }

    @Test
    void nearWhiteByDay() {
        double[] c = at(1);
        for (double v : c) {
            assertTrue(v > 0.9 && v < 1.05, "day channel " + v);
        }
        assertTrue(Math.abs(c[0] - c[2]) < 0.1, "day fog should be about neutral");
    }

    @Test
    void darkBlueAtNight() {
        double[] c = at(-1);
        assertTrue(Math.max(c[0], Math.max(c[1], c[2])) < 0.25, "night fog too bright");
        assertTrue(c[2] > c[0], "night fog should lean blue");
    }

    @Test
    void warmAtSunrise() {
        double[] c = at(0);
        assertTrue(c[0] > c[2] + 0.2, "sunrise fog should be warm");
    }
}
