// Written by Gemini.
package dev.brights0ng.empire.rules;

/**
 * Pure utility curves, Culinary doubled-output probability, rookie cooking fumble outcomes, and recipe priority
 * comparison for {@link Occupation#CHEF} (Bright, 2026-11-28; zero Minecraft imports).
 */
public final class ChefUtility {

    /** Rookie Culinary fumble outcomes below {@link CivilianSkills#ROOKIE_SKILL_CEILING} (0.25). */
    public enum FumbleOutcome {
        /** Dish finishes slightly aged into Simple Spoilage's RIPE stage. */
        LOWER_FRESHNESS_RIPE,
        /** Dish finishes noticeably aged into Simple Spoilage's STALE stage (rare). */
        LOWER_FRESHNESS_STALE,
        /** Dish burns into {@code empire:charred_scrap}. */
        CHARRED_SCRAP
    }

    // PROVISIONAL: Base weights fed into TaskUtility: Gate * (BaseWeight * Urgency + MomentumBonus)
    public static final double BASE_END_SHIFT_WEIGHT = 200.0;
    public static final double BASE_COLLECT_OUTPUT_WEIGHT = 165.0;
    public static final double BASE_STORE_FOOD_WEIGHT = 150.0;
    public static final double BASE_STOCK_COOLERS_WEIGHT = 140.0;
    public static final double BASE_STOCK_FUEL_WEIGHT = 130.0;
    public static final double BASE_COOK_STATION_WEIGHT = 100.0;
    public static final double BASE_CRAFT_FOOD_WEIGHT = 95.0;
    public static final double BASE_PICKUP_WEIGHT = 70.0;
    public static final double BASE_WAIT_WEIGHT = 10.0;

    /** Ticks between work checks while a chef idles in the cookhouse (15 seconds = 300 ticks). */
    public static final int IDLE_WORK_RECHECK_TICKS = 300;
    /** Base container transfer duration in ticks (shared cadence with Farmer/Fisher). */
    public static final int TRANSFER_BASE_TICKS = FarmerUtility.TRANSFER_BASE_TICKS;
    /** PROVISIONAL: base ticks to load/tend a cooking station (smoker/furnace) at Simple 1.0x speed. */
    public static final int STATION_INTERACT_BASE_TICKS = 16;
    /** PROVISIONAL: base ticks to craft one food recipe batch at a crafting table at Simple 1.0x speed. */
    public static final int CRAFT_FOOD_BASE_TICKS = 36;
    /** PROVISIONAL: base hunger exhaustion per cooking station tend/collect action. */
    public static final float COOK_EXHAUSTION = 0.02F;
    /** PROVISIONAL: base hunger exhaustion per crafting table food preparation. */
    public static final float CRAFT_EXHAUSTION = 0.03F;

    /** Skill level at which Culinary doubled-output bonus starts scaling above 0% (Bright, 2026-11-28). */
    public static final double DOUBLE_OUTPUT_START_SKILL = 0.50;
    /** Maximum Culinary doubled-output chance at Mastery 1.0 (20%; Bright, 2026-11-28). */
    public static final double DOUBLE_OUTPUT_MAX_CHANCE = 0.20;

    /** Fumble outcome split when Simple Spoilage is loaded: 55% RIPE, 15% STALE (rare), 30% CHARRED_SCRAP. */
    public static final double FUMBLE_RIPE_SHARE = 0.55;
    public static final double FUMBLE_STALE_SHARE = 0.15;

    /**
     * Chance to double a cooked/crafted food output by Culinary skill {@code s} in {@code [0, 1]} (Bright, 2026-11-28):
     * {@code 0%} for {@code s <= 0.50}, scaling linearly to {@code 20%} at {@code s = 1.00}.
     */
    public static double doubleOutputChance(double culinaryLevel) {
        double s = clamp01(culinaryLevel);
        if (s <= DOUBLE_OUTPUT_START_SKILL) {
            return 0.0;
        }
        double frac = (s - DOUBLE_OUTPUT_START_SKILL) / (1.0 - DOUBLE_OUTPUT_START_SKILL);
        return DOUBLE_OUTPUT_MAX_CHANCE * frac;
    }

    /**
     * Picks the rookie Culinary fumble outcome from a uniform {@code roll01} in {@code [0, 1)}.
     * When Simple Spoilage is absent, all rookie cooking fumbles burn into {@link FumbleOutcome#CHARRED_SCRAP}.
     */
    public static FumbleOutcome pickFumbleOutcome(boolean spoilageLoaded, double roll01) {
        if (!spoilageLoaded) {
            return FumbleOutcome.CHARRED_SCRAP;
        }
        double r = clamp01(roll01);
        if (r < FUMBLE_RIPE_SHARE) {
            return FumbleOutcome.LOWER_FRESHNESS_RIPE;
        }
        if (r < FUMBLE_RIPE_SHARE + FUMBLE_STALE_SHARE) {
            return FumbleOutcome.LOWER_FRESHNESS_STALE;
        }
        return FumbleOutcome.CHARRED_SCRAP;
    }

    /**
     * Compares two candidate cooking/crafting jobs for Chef selection (Bright, 2026-11-28):
     * returns negative if A is preferred over B.
     * <ol>
     *   <li>Higher hunger-filling nutrition wins first.</li>
     *   <li>Then higher saturation (tie-breaker among equal nutrition).</li>
     *   <li>Then older ingredient age (larger {@code oldestIngredientAgeTicks} wins: oldest non-rotting used first).</li>
     * </ol>
     */
    public static int compareRecipePriority(int nutritionA, float saturationA, long oldestAgeA,
                                            int nutritionB, float saturationB, long oldestAgeB) {
        int byNutrition = Integer.compare(nutritionB, nutritionA);
        if (byNutrition != 0) {
            return byNutrition;
        }
        int byAge = Long.compare(oldestAgeB, oldestAgeA);
        if (byAge != 0) {
            return byAge;
        }
        return Float.compare(saturationB, saturationA);
    }

    /** Urgency for collecting finished cooked outputs waiting in cooking stations. */
    public static double collectOutputUrgency(int readyOutputCount) {
        if (readyOutputCount <= 0) {
            return 0.0;
        }
        return clamp(0.75 + 0.25 * Math.min(1.0, readyOutputCount / 16.0), 0.75, 1.0);
    }

    /** Urgency for storing finished cooked food or work items into ice boxes / cold storage. */
    public static double storeFoodUrgency(double pocketFillFraction, boolean hasCookedFood, boolean hasActiveWork) {
        double f = clamp01(pocketFillFraction);
        if (f >= 0.85) {
            return 1.25;
        }
        if (hasCookedFood) {
            return hasActiveWork ? Math.max(0.70, f) : 1.0;
        }
        return hasActiveWork ? f * f * 0.40 : (f > 0.0 ? 0.55 : 0.0);
    }

    /** Urgency for refilling ice chests / Cold Sweat iceboxes with ice/coolants. */
    public static double stockCoolersUrgency(int emptyCoolerCount, int lowCoolerCount) {
        if (emptyCoolerCount > 0) {
            return 1.0;
        }
        return lowCoolerCount > 0 ? 0.75 : 0.0;
    }

    /** Urgency for keeping smokers/furnaces stocked with fuel. */
    public static double stockFuelUrgency(int emptyFuelStations, int lowFuelStations) {
        if (emptyFuelStations > 0) {
            return 0.95;
        }
        return lowFuelStations > 0 ? 0.65 : 0.0;
    }

    /** Urgency for loading ingredients into an open cooking station (smoker/furnace). */
    public static double cookStationUrgency(boolean hasLoadableStation) {
        return hasLoadableStation ? 0.90 : 0.0;
    }

    /** Urgency for crafting a vanilla food recipe at a crafting table. */
    public static double craftFoodUrgency(boolean hasCraftableRecipe, int bestCraftNutrition, int bestSmeltNutrition) {
        if (!hasCraftableRecipe) {
            return 0.0;
        }
        // When crafting fills strictly more hunger than the best smelt/smoke option, boost urgency so higher nutrition wins!
        if (bestCraftNutrition > bestSmeltNutrition) {
            return 1.05;
        }
        return 0.85;
    }

    /** Urgency for picking up stray drops on the cookhouse floor. */
    public static double pickupUrgency(int strayCount) {
        if (strayCount <= 0) {
            return 0.0;
        }
        return clamp(0.55 + 0.40 * Math.min(1.0, strayCount / 8.0), 0.55, 0.95);
    }

    private static double clamp01(double value) {
        if (!Double.isFinite(value) || value <= 0.0) {
            return 0.0;
        }
        return Math.min(1.0, value);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private ChefUtility() {
    }
}
