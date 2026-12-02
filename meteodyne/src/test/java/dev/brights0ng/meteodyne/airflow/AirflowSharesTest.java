// Written by Claude (GreedyFluids M8f f2: the air thread's budget shared by player).
package dev.brights0ng.meteodyne.airflow;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import dev.brights0ng.meteodyne.airflow.AirflowShares.Rule;
import org.junit.jupiter.api.Test;

/** GreedyFluids M8f f2: how the budget is shared over the owners' slices (decision 67), with f1's natural mix. */
class AirflowSharesTest {

    /** f1's natural mix on the 1 °C far tier, % of a core: desert, campfire, house, the cave with its secondary. */
    static final double[] MIX = {0.62, 2.81, 11.92, 17.35};
    static final double BAR = 25;

    @Test
    void withinTheBudgetEveryoneGetsTheirDemand() {
        for (Rule rule : Rule.values()) {
            assertArrayEquals(MIX, AirflowShares.allot(MIX, 40, rule), 1e-12, rule.name());
            assertArrayEquals(MIX, AirflowShares.allot(MIX, Double.POSITIVE_INFINITY, rule), 1e-12, rule.name());
        }
    }

    @Test
    void overTheBudgetTheAllotmentsSumToItAndNoneExceedsItsDemand() {
        for (Rule rule : Rule.values()) {
            double[] got = AirflowShares.allot(MIX, BAR, rule);
            assertEquals(BAR, Arrays.stream(got).sum(), 1e-6, rule.name());
            for (int i = 0; i < MIX.length; i++) {
                assertTrue(got[i] <= MIX[i] + 1e-9, rule + " owner " + i);
            }
            assertEquals(MIX[0], got[0], 1e-9, rule + ": the light players keep all they need");
            assertEquals(MIX[1], got[1], 1e-9, rule + ": the light players keep all they need");
        }
    }

    @Test
    void theRulesShareWhatTheLightPlayersLeave() {
        double[] same = AirflowShares.allot(MIX, BAR, Rule.SAME_FRACTION);
        double f = (BAR - MIX[0] - MIX[1]) / (MIX[2] + MIX[3]);
        assertEquals(f, same[2] / MIX[2], 1e-6, "the house and the cave get the same fraction");
        assertEquals(f, same[3] / MIX[3], 1e-6, "the house and the cave get the same fraction");
        double[] even = AirflowShares.allot(MIX, BAR, Rule.EVEN_TIME);
        double level = (BAR - MIX[0] - MIX[1]) / 2;
        assertEquals(level, even[2], 1e-6, "the house and the cave get the same time");
        assertEquals(level, even[3], 1e-6, "the house and the cave get the same time");
        double[] cheaper = AirflowShares.allot(MIX, BAR, Rule.CHEAPER_FIRST);
        assertEquals(MIX[2], cheaper[2], 1e-9, "the house, the cheaper, in full");
        assertEquals(BAR - MIX[0] - MIX[1] - MIX[2], cheaper[3], 1e-6, "the cave takes the rest");
    }

    @Test
    void anOwnerJustOverTheirSliceKeepsTheSlice() {
        // slices of 10: one owner wants 11, one 40; a shared fraction (20 / 51) of 11 would be under the slice
        double[] want = {11, 40, 0.5};
        double budget = 30;
        for (Rule rule : Rule.values()) {
            double[] got = AirflowShares.allot(want, budget, rule);
            assertTrue(got[0] >= Math.min(want[0], budget / 3) - 1e-9, rule + ": " + Arrays.toString(got));
            assertEquals(budget, Arrays.stream(got).sum(), 1e-6, rule.name());
        }
    }
}
