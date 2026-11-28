// Written by Gemini.
package dev.brights0ng.empire.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.brights0ng.empire.rules.FisherUtility.CatchCategory;
import dev.brights0ng.empire.rules.FisherUtility.FumbleOutcome;

class FisherUtilityTest {

    @Test
    void waterRateScalesLinearlyUpToFullAtOneHundredBlocks() {
        assertEquals(0.0, FisherUtility.waterRateMultiplier(0), 1e-9);
        assertEquals(0.10, FisherUtility.waterRateMultiplier(10), 1e-9);
        assertEquals(0.50, FisherUtility.waterRateMultiplier(50), 1e-9);
        assertEquals(1.00, FisherUtility.waterRateMultiplier(100), 1e-9);
        assertEquals(1.00, FisherUtility.waterRateMultiplier(5000), 1e-9);

        // At 100 blocks, 1.0x speed/prod/skill, scaled ticks match vanilla base minus Lure reduction.
        assertEquals(300, FisherUtility.scaledLureTicks(300, 0, 100, 1.0, 1.0, 1.0));
        assertEquals(200, FisherUtility.scaledLureTicks(300, 100, 100, 1.0, 1.0, 1.0));
        // At 50 blocks (50% rate), wait time doubles.
        assertEquals(600, FisherUtility.scaledLureTicks(300, 0, 50, 1.0, 1.0, 1.0));
        // At Mastered skill (2.5x speed) on 100 blocks, wait time drops 2.5x.
        assertEquals(120, FisherUtility.scaledLureTicks(300, 0, 100, 1.0, 1.0, 2.5));
        // Clamped within safe bounds.
        assertEquals(FisherUtility.MIN_SCALED_LURE_TICKS, FisherUtility.scaledLureTicks(100, 300, 100, 2.0, 1.0, 2.5));
        assertTrue(FisherUtility.scaledLureTicks(600, 0, 10, 0.5, 0.5, 0.5) <= FisherUtility.MAX_SCALED_LURE_TICKS);
    }

    @Test
    void anglingSkillJunkAndTreasureCurvesMatchSpecExactly() {
        // Junk: 50% at 0.0 -> 5% at 0.5 -> 0.5% at 1.0 (exponential 0.5 * 10^(-2s))
        assertEquals(0.50, FisherUtility.junkChance(0.0), 1e-9);
        assertEquals(0.05, FisherUtility.junkChance(0.5), 1e-9);
        assertEquals(0.005, FisherUtility.junkChance(1.0), 1e-9);
        // Non-linear rapid drop in the first half.
        assertTrue(FisherUtility.junkChance(0.25) < 0.20, "junk drops quickly before 0.5");

        // Treasure (work): 0% at 0.0 -> 1.25% at 0.5 -> 2.5% at 1.0 (linear)
        assertEquals(0.0000, FisherUtility.treasureChance(0.0, true, 0), 1e-9);
        assertEquals(0.0125, FisherUtility.treasureChance(0.5, true, 0), 1e-9);
        assertEquals(0.0250, FisherUtility.treasureChance(1.0, true, 0), 1e-9);

        // Hobby fishing: strictly 0% treasure even at Mastery with Luck of the Sea III.
        assertEquals(0.0, FisherUtility.treasureChance(1.0, false, 3), 1e-9);

        // Fish is the remaining share and sums to 1.0.
        for (double s : new double[] {0.0, 0.25, 0.5, 0.75, 1.0}) {
            double total = FisherUtility.junkChance(s)
                    + FisherUtility.treasureChance(s, true, 0)
                    + FisherUtility.fishChance(s, true, 0);
            assertEquals(1.0, total, 1e-9);
        }

        // Category roll boundaries.
        assertEquals(CatchCategory.JUNK, FisherUtility.rollCatchCategory(0.0, true, 0, 0.49));
        assertEquals(CatchCategory.FISH, FisherUtility.rollCatchCategory(0.0, true, 0, 0.50));
        assertEquals(CatchCategory.JUNK, FisherUtility.rollCatchCategory(0.5, true, 0, 0.049));
        assertEquals(CatchCategory.TREASURE, FisherUtility.rollCatchCategory(0.5, true, 0, 0.055));
        assertEquals(CatchCategory.FISH, FisherUtility.rollCatchCategory(0.5, true, 0, 0.07));
        // Hobby roll in treasure band resolves to FISH instead.
        assertEquals(CatchCategory.FISH, FisherUtility.rollCatchCategory(0.5, false, 0, 0.055));
    }

    @Test
    void rookieFumbleOutcomeAndTaskPriorities() {
        assertEquals(FumbleOutcome.MISSED_BITE, FisherUtility.pickFumbleOutcome(false, 0.0));
        assertEquals(FumbleOutcome.MISSED_BITE, FisherUtility.pickFumbleOutcome(false, 0.9));
        assertEquals(FumbleOutcome.ESCAPED_FISH, FisherUtility.pickFumbleOutcome(true, 0.25));
        assertEquals(FumbleOutcome.MISSED_BITE, FisherUtility.pickFumbleOutcome(true, 0.75));

        double dumpFull = FisherUtility.BASE_DUMP_WEIGHT * FisherUtility.dumpUrgency(1.0, true);
        double chaseFish = FisherUtility.BASE_CHASE_FISH_WEIGHT * FisherUtility.chaseFishUrgency(true);
        double fetchRod = FisherUtility.BASE_FETCH_WEIGHT * FisherUtility.fetchUrgency(true);
        double fishDock = FisherUtility.BASE_FISH_WEIGHT * FisherUtility.fishUrgency(true);
        double idleDump = FisherUtility.BASE_DUMP_WEIGHT * FisherUtility.dumpUrgency(0.1, false);
        double idleWait = FisherUtility.BASE_WAIT_WEIGHT * 1.0;

        assertTrue(dumpFull > chaseFish, "full dump beats chasing fish");
        assertTrue(chaseFish > fetchRod, "chasing escaped fish beats fetch");
        assertTrue(fetchRod > fishDock, "fetching rod beats fish");
        assertTrue(idleDump > idleWait, "idle partial dump beats waiting");
    }
}
