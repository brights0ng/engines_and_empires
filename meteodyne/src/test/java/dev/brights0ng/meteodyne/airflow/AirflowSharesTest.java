// Written by Claude (GreedyFluids M8f f2: the air thread's budget shared by player; decision 73).
package dev.brights0ng.meteodyne.airflow;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

/** GreedyFluids M8f f2: how the budget is shared over the owners' slices (decisions 67, 73), with f1's natural mix. */
class AirflowSharesTest {

    /** f1's natural mix on the 1 °C far tier, % of a core: desert, campfire, house, the cave with its secondary. */
    static final double[] MIX = {0.62, 2.81, 11.92, 17.35};
    static final double BAR = 25;

    @Test
    void withinTheBudgetEveryoneGetsTheirDemand() {
        assertArrayEquals(MIX, AirflowShares.allot(MIX, 40), 1e-12);
        assertArrayEquals(MIX, AirflowShares.allot(MIX, Double.POSITIVE_INFINITY), 1e-12);
    }

    @Test
    void overTheBudgetTheAllotmentsSumToItAndNoneExceedsItsDemand() {
        double[] got = AirflowShares.allot(MIX, BAR);
        assertEquals(BAR, Arrays.stream(got).sum(), 1e-6);
        for (int i = 0; i < MIX.length; i++) {
            assertTrue(got[i] <= MIX[i] + 1e-9, "owner " + i);
        }
        assertEquals(MIX[0], got[0], 1e-9, "the light players keep all they need");
        assertEquals(MIX[1], got[1], 1e-9, "the light players keep all they need");
    }

    @Test
    void theHouseAndTheCaveGetTheSameFractionOfWhatTheyNeed() {
        double[] same = AirflowShares.allot(MIX, BAR);
        double f = (BAR - MIX[0] - MIX[1]) / (MIX[2] + MIX[3]);
        assertEquals(f, same[2] / MIX[2], 1e-6, "the house and the cave get the same fraction");
        assertEquals(f, same[3] / MIX[3], 1e-6, "the house and the cave get the same fraction");
    }

    @Test
    void anOwnerJustOverTheirSliceKeepsTheSlice() {
        // slices of 10: one owner wants 11, one 40; a shared fraction (20 / 51) of 11 would be under the slice
        double[] want = {11, 40, 0.5};
        double budget = 30;
        double[] got = AirflowShares.allot(want, budget);
        assertEquals(10, got[0], 1e-9, "the slice: " + Arrays.toString(got));
        assertEquals(budget, Arrays.stream(got).sum(), 1e-6);
    }
}
