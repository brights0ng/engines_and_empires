package dev.brights0ng.meteodyne.cloud.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.brights0ng.meteodyne.cloud.CloudType;

/** Radiation and valley fog (fog pass 2): when it forms, how thick and deep, the frequency setting. */
public class GroundFogTest {

    /** A calm, clear, stable night at {@code rh}, in a hollow {@code hollow} blocks deep, frequency 1. */
    static GroundFog.Fog night(double rh, double hollow) {
        return GroundFog.of(rh, rh - 0.1, 1, 0, -3, hollow, 0, 0, 0, 1);
    }

    @Test
    void calmClearSaturatedNightsFog() {
        GroundFog.Fog flat = night(1.02, 0);
        GroundFog.Fog valley = night(1.02, 40);
        assertTrue(flat.any(), "flat ground fogs: " + flat);
        assertTrue(valley.density() > flat.density(), "a hollow fogs thicker: " + valley + " vs " + flat);
        assertTrue(valley.depth() > flat.depth(), "and deeper");
        assertTrue(valley.depth() <= GroundFog.MAX_DEPTH && flat.depth() >= 0.3 * GroundFog.MIN_DEPTH);
        assertTrue(valley.depth() <= GroundFog.depthFor(valley.density()), "the synced depth is the hollow's");
        assertTrue(valley.visibility() < 60, "thick valley fog: " + valley.visibility());
    }

    @Test
    void depthsFollowTheConfig() {
        try {
            GroundFog.setDepths(10, 5);
            assertEquals(10, GroundFog.depthFor(1), 1e-9, "max is kept at least min");
            GroundFog.setDepths(8, 64);
            assertEquals(64, GroundFog.depthFor(1), 1e-9);
            assertEquals(8 + 56 * 0.5, GroundFog.depthFor(0.5), 1e-9);
            assertEquals(0, GroundFog.depthFor(0), 1e-9);
        } finally {
            GroundFog.setDepths(GroundFog.MIN_DEPTH, GroundFog.MAX_DEPTH);
        }
    }

    @Test
    void windCloudDryAirOrDaytimeStopIt() {
        assertFalse(GroundFog.of(1.02, 0.92, 7, 0, -3, 40, 0, 0, 0, 1).any(), "wind mixes it away");
        assertFalse(GroundFog.of(1.02, 0.92, 1, 0.9, -3, 40, 0, 0, 0, 1).any(), "overcast: no radiative cooling");
        assertFalse(night(0.88, 40).any(), "dry air");
        assertFalse(GroundFog.of(0.8, 0.9, 1, 0, 1.5, 40, 0.5, 13, 0, 1).any(), "a summer afternoon burns it off");
    }

    @Test
    void valleysCoolInto() {
        assertTrue(night(0.955, 40).any());
    }

    /** Bright 2026-12-04: fog lingered to mid-morning; all of it gone by day time 500 (6:30). */
    @Test
    void theSunBurnsItOffSoonAfterSunrise() {
        GroundFog.Fog dawn = GroundFog.of(1.05, 0.95, 1, 0, -3, 40, 0, 5.25, 0, 1);
        GroundFog.Fog sunrise = GroundFog.of(1.05, 0.95, 1, 0, -3, 40, 0, 6, 0, 1);
        GroundFog.Fog gone = GroundFog.of(1.05, 0.95, 1, 0, -3, 40, 0, 6.5, 0, 1);
        GroundFog.Fog evening = GroundFog.of(1.05, 0.95, 1, 0, -3, 40, 0, 20, 0, 1);
        assertTrue(dawn.density() > 0.9, "thick before sunrise: " + dawn);
        assertTrue(sunrise.density() < dawn.density() && sunrise.any(), "thinning at sunrise: " + sunrise);
        assertFalse(gone.any(), "gone by 6:30 (day time 500): " + gone);
        assertTrue(evening.any(), "evening fog can form again");
    }

    @Test
    void valleysCoolIntoToo() {
        // Just short of saturation: the flat stays clear, the hollow's drained cold air fogs.
        assertFalse(night(0.955, 0).any());
        assertTrue(night(0.955, 40).any());
    }

    @Test
    void winterValleyFogLastsTheDay() {
        // Midwinter afternoon in a deep hollow under a high, the air mass nearly saturated on average.
        GroundFog.Fog trapped = GroundFog.of(0.9, 1.0, 1, 0, 1, 40, -1, 14, 0.8, 1);
        GroundFog.Fog open = GroundFog.of(0.9, 1.0, 1, 0, 1, 0, -1, 14, 0.8, 1);
        GroundFog.Fog summer = GroundFog.of(0.9, 1.0, 1, 0, 1, 40, 1, 14, 0.8, 1);
        assertTrue(trapped.any(), "the cold pool keeps it: " + trapped);
        assertFalse(open.any(), "open ground clears");
        assertFalse(summer.any(), "summer hollows clear");
    }

    @Test
    void frequencyLowersTheHumidityNeeded() {
        assertFalse(night(0.955, 0).any());
        assertTrue(GroundFog.of(0.955, 0.85, 1, 0, -3, 0, 0, 0, 0, 2).any(), "twice as often");
        assertFalse(GroundFog.of(1.1, 1.0, 0, 0, -3, 40, 0, 0, 0, 0).any(), "0 is off");
    }

    @Test
    void visibilityRunsThinToThick() {
        assertEquals(GroundFog.THIN_VISIBILITY, GroundFog.visibility(0.0101), 30);
        assertEquals(GroundFog.THICK_VISIBILITY, GroundFog.visibility(1), 1e-9);
        assertTrue(Double.isInfinite(GroundFog.visibility(0)));
    }

    /** The diagnostics: a calm humid night gives ground fog, no longer a night stratus deck. */
    @Test
    void diagnosisGivesFogNotNightStratus() {
        double previous = GroundFog.frequency();
        GroundFog.setFrequency(1);
        try {
            CloudDiagnostics.Air air = CloudDiagnosticsTest.air(10, 0.85, 0, 0);
            CloudDiagnostics.Need n = CloudDiagnostics.diagnose(0, 0, air, CloudDiagnostics.Systems.NONE,
                    CloudDiagnosticsTest.NIGHT, 0);
            System.out.println("humid night:" + n.describe());
            assertTrue(n.fog().any(), n.describe());
            assertFalse("stable humid air".equals(n.sourceOf(CloudType.STRATUS)), n.describe());
            CloudDiagnostics.Need sea = CloudDiagnostics.diagnose(0, 0, CloudDiagnosticsTest.air(10, 0.85, 0, 2),
                    CloudDiagnostics.Systems.NONE, CloudDiagnosticsTest.NIGHT, 0);
            assertFalse(sea.fog().any(), "sea fog is a later pass");
        } finally {
            GroundFog.setFrequency(previous);
        }
    }
}
