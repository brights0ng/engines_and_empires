// Written by Gemini.
package dev.brights0ng.empire.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.brights0ng.empire.rules.ChefUtility.FumbleOutcome;

class ChefUtilityTest {

    @Test
    void culinaryDoubleOutputChanceScalesFromHalfToMastery() {
        assertEquals(0.0, ChefUtility.doubleOutputChance(0.0), 1e-9);
        assertEquals(0.0, ChefUtility.doubleOutputChance(0.25), 1e-9);
        assertEquals(0.0, ChefUtility.doubleOutputChance(0.50), 1e-9);
        assertEquals(0.10, ChefUtility.doubleOutputChance(0.75), 1e-9);
        assertEquals(0.20, ChefUtility.doubleOutputChance(1.00), 1e-9);
        assertEquals(0.20, ChefUtility.doubleOutputChance(1.50), 1e-9);
        assertEquals(0.0, ChefUtility.doubleOutputChance(-0.2), 1e-9);
    }

    @Test
    void rookieFumbleOutcomesMatchSpoilagePresenceAndShares() {
        // Without spoilage loaded, all rookie cooking fumbles turn into charred scrap.
        assertEquals(FumbleOutcome.CHARRED_SCRAP, ChefUtility.pickFumbleOutcome(false, 0.0));
        assertEquals(FumbleOutcome.CHARRED_SCRAP, ChefUtility.pickFumbleOutcome(false, 0.5));
        assertEquals(FumbleOutcome.CHARRED_SCRAP, ChefUtility.pickFumbleOutcome(false, 0.99));

        // With spoilage loaded: ripe (common), stale (rare), charred scrap.
        assertEquals(FumbleOutcome.LOWER_FRESHNESS_RIPE, ChefUtility.pickFumbleOutcome(true, 0.0));
        assertEquals(FumbleOutcome.LOWER_FRESHNESS_RIPE, ChefUtility.pickFumbleOutcome(true, 0.54));
        assertEquals(FumbleOutcome.LOWER_FRESHNESS_STALE, ChefUtility.pickFumbleOutcome(true, 0.56));
        assertEquals(FumbleOutcome.LOWER_FRESHNESS_STALE, ChefUtility.pickFumbleOutcome(true, 0.69));
        assertEquals(FumbleOutcome.CHARRED_SCRAP, ChefUtility.pickFumbleOutcome(true, 0.71));
        assertEquals(FumbleOutcome.CHARRED_SCRAP, ChefUtility.pickFumbleOutcome(true, 0.99));
    }

    @Test
    void recipePriorityPrefersHigherNutritionThenOlderIngredientsThenSaturation() {
        // Higher nutrition wins even over older ingredients.
        assertTrue(ChefUtility.compareRecipePriority(8, 12.8F, 0L, 5, 6.0F, 50_000L) < 0);
        // Equal nutrition: older ingredient wins.
        assertTrue(ChefUtility.compareRecipePriority(5, 6.0F, 40_000L, 5, 10.0F, 1_000L) < 0);
        // Equal nutrition and age: higher saturation wins.
        assertTrue(ChefUtility.compareRecipePriority(6, 7.2F, 1_000L, 6, 4.0F, 1_000L) < 0);
        assertEquals(0, ChefUtility.compareRecipePriority(5, 6.0F, 100L, 5, 6.0F, 100L));
    }

    @Test
    void chefTaskUrgencyCurvesPrioritizeOutputsCoolersFuelAndHigherNutritionCrafts() {
        assertEquals(0.0, ChefUtility.collectOutputUrgency(0), 1e-9);
        assertTrue(ChefUtility.collectOutputUrgency(1) >= 0.75);
        assertEquals(1.0, ChefUtility.collectOutputUrgency(16), 1e-9);

        assertEquals(1.0, ChefUtility.stockCoolersUrgency(1, 0), 1e-9);
        assertEquals(0.75, ChefUtility.stockCoolersUrgency(0, 1), 1e-9);
        assertEquals(0.0, ChefUtility.stockCoolersUrgency(0, 0), 1e-9);

        assertEquals(0.95, ChefUtility.stockFuelUrgency(1, 0), 1e-9);
        assertEquals(0.65, ChefUtility.stockFuelUrgency(0, 1), 1e-9);
        assertEquals(0.0, ChefUtility.stockFuelUrgency(0, 0), 1e-9);

        // Crafting a higher-nutrition dish (e.g. Rabbit Stew 10 vs Steak 8) outscores cooking station load!
        double craftHigherScore = ChefUtility.BASE_CRAFT_FOOD_WEIGHT * ChefUtility.craftFoodUrgency(true, 10, 8);
        double cookScore = ChefUtility.BASE_COOK_STATION_WEIGHT * ChefUtility.cookStationUrgency(true);
        assertTrue(craftHigherScore > cookScore,
                "higher-nutrition craft (" + craftHigherScore + ") beats lower-nutrition smelt (" + cookScore + ")");

        // Lower-nutrition craft (Bread 5 vs Steak 8) yields to higher-nutrition smoking!
        double craftLowerScore = ChefUtility.BASE_CRAFT_FOOD_WEIGHT * ChefUtility.craftFoodUrgency(true, 5, 8);
        assertTrue(cookScore > craftLowerScore,
                "higher-nutrition smelt (" + cookScore + ") beats lower-nutrition craft (" + craftLowerScore + ")");
    }
}
