package dev.brights0ng.meteodyne.fog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The fog overhaul's physics (2026-12-04): Bright's scenarios come out of the default tables and the bands.
 */
class FogModelTest {

    private static final double[] RAIN = {0, 500, 50};
    private static final double[] SNOW = {500, 50, 15};

    private static double visibility(double strength, double snow) {
        return FogModel.visibilityFor(FogModel.precipitationExtinction(strength, snow, RAIN, SNOW));
    }

    @Test
    void tablesGiveTheirVisibilities() {
        assertEquals(500, visibility(0.55, 0), 1e-6);
        assertEquals(50, visibility(1.0, 0), 1e-6);
        assertEquals(500, visibility(0.15, 1), 1e-6);
        assertEquals(50, visibility(0.55, 1), 1e-6);
        assertEquals(15, visibility(1.0, 1), 1e-6);
    }

    @Test
    void lightRainAddsNoFog() {
        assertTrue(Double.isInfinite(visibility(0.15, 0)));
        assertTrue(Double.isInfinite(visibility(0.05, 0)));
        // Faint until properly moderate: past the render distance a little above light.
        assertTrue(visibility(0.3, 0) > 5_000);
        assertTrue(Double.isInfinite(visibility(0, 1)));
    }

    @Test
    void fogGrowsSmoothlyWithStrength() {
        double last = Double.POSITIVE_INFINITY;
        for (int i = 1; i <= 100; i++) {
            double v = visibility(i / 100.0, 0);
            assertTrue(v <= last, "rain visibility must not rise with strength at " + i);
            last = v;
        }
        last = Double.POSITIVE_INFINITY;
        for (int i = 1; i <= 100; i++) {
            double v = visibility(i / 100.0, 1);
            assertTrue(v <= last, "snow visibility must not rise with strength at " + i);
            last = v;
        }
    }

    @Test
    void snowShareBlendsBetween() {
        double rain = visibility(0.55, 0);
        double half = visibility(0.55, 0.5);
        double snow = visibility(0.55, 1);
        assertTrue(snow < half && half < rain);
        assertEquals(Math.sqrt(rain * snow), half, 1e-6);
    }

    @Test
    void cloudOverheadGoneInHeavyRainFaintInModerate() {
        // Camera at y 70 under a base at 170: 100 blocks of rain overhead.
        FogModel.Band[] heavy = {new FogModel.Band(FogModel.extinctionFor(50), -1e4, 170)};
        FogModel.Band[] moderate = {new FogModel.Band(FogModel.extinctionFor(500), -1e4, 170)};
        double up = 200 - 70;
        assertTrue(FogModel.transmittance(heavy, 70, 0, up, 0, 3000) < 0.001);
        double t = FogModel.transmittance(moderate, 70, 0, up, 0, 3000);
        assertTrue(t > 0.3 && t < 0.6, "moderate rain overhead: " + t);
        // The path above the band doesn't count.
        assertEquals(Math.exp(-FogModel.extinctionFor(500) * 100), t, 1e-9);
        // Toward the horizon it is far thicker.
        assertTrue(FogModel.transmittance(moderate, 70, 2000, 130, 0, 3000) < 0.01);
    }

    @Test
    void levelRayInsideBandCountsAll() {
        FogModel.Band[] b = {new FogModel.Band(0.01, 0, 100)};
        assertEquals(Math.exp(-1), FogModel.transmittance(b, 50, 100, 0, 0, 1000), 1e-9);
        assertEquals(1, FogModel.transmittance(b, 150, 100, 0, 0, 1000), 1e-12);
        // Cut off at the max length.
        assertEquals(Math.exp(-0.5), FogModel.transmittance(b, 50, 1000, 0, 0, 50), 1e-9);
    }

    @Test
    void rayFromAboveIntoTheBand() {
        // From y 200 down to y 0 through a band 0-100: half the line is inside.
        FogModel.Band[] b = {new FogModel.Band(0.02, 0, 100)};
        assertEquals(Math.exp(-0.02 * 100), FogModel.transmittance(b, 200, 0, -200, 0, 1000), 1e-9);
    }

    @Test
    void terrainFogIsGradualAndFullAtTheEnd() {
        double ext = FogModel.extinctionFor(50);
        double end = FogModel.fogEnd(ext, 192);
        assertTrue(end < 192 && end > 50);
        assertEquals(0, FogModel.terrainFog(ext, end, 0), 1e-12);
        assertTrue(FogModel.terrainFog(ext, end, 10) > 0.3, "fog already at 10 blocks, no hard start");
        assertEquals(0.98, FogModel.terrainFog(ext, end, 50), 0.005);
        assertEquals(1, FogModel.terrainFog(ext, end, end), 1e-9);
        // Clear air: nothing until the last fifth of the render distance.
        assertEquals(0, FogModel.terrainFog(0, 192, 150), 1e-12);
        assertEquals(1, FogModel.terrainFog(0, 192, 192), 1e-12);
    }

    @Test
    void startEncodingRoundTrips() {
        for (double ext : new double[] {0, 1e-4, 0.0078, 0.078, 0.3}) {
            float s = FogModel.encodeStart(ext);
            assertTrue(s < 0);
            assertTrue(FogModel.encoded(s));
            assertEquals(ext, FogModel.decodeStart(s), Math.max(1e-6, ext * 1e-5));
        }
        // Vanilla's own negative starts (water, spectator lava: -8) are not ours.
        assertTrue(!FogModel.encoded(-8f));
        assertTrue(!FogModel.encoded(0f));
    }

    @Test
    void hazeFollowsDarkness() {
        assertEquals(0, FogModel.hazeExtinction(0, 400), 1e-12);
        assertEquals(FogModel.extinctionFor(400), FogModel.hazeExtinction(1, 400), 1e-12);
        assertTrue(FogModel.hazeExtinction(0.5, 400) < 0.5 * FogModel.extinctionFor(400));
    }
}
