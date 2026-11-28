// Written by Gemini.
package dev.brights0ng.empire.rules;

/**
 * Pure utility curves, water-size catch-rate scaling, Angling skill loot-category probabilities, and rookie fumble
 * outcomes for {@link Occupation#FISHER} and hobby fishing (Bright, 2026-11-27; zero Minecraft imports).
 */
public final class FisherUtility {

    /** Fishing loot category corresponding to vanilla's {@code fishing/junk}, {@code fishing/treasure}, {@code fishing/fish}. */
    public enum CatchCategory {
        JUNK,
        TREASURE,
        FISH
    }

    /** Rookie Angling fumble outcomes below {@link CivilianSkills#ROOKIE_SKILL_CEILING} (0.25). */
    public enum FumbleOutcome {
        /** Reeled in too early/late — catches nothing. */
        MISSED_BITE,
        /** Fish shook loose off the hook onto land as a live flopping fish entity the fisher tries to kill. */
        ESCAPED_FISH
    }

    // PROVISIONAL: Base weights fed into TaskUtility: Gate * (BaseWeight * Urgency + MomentumBonus)
    public static final double BASE_END_SHIFT_WEIGHT = 200.0;
    public static final double BASE_DUMP_WEIGHT = 150.0;
    public static final double BASE_CHASE_FISH_WEIGHT = 145.0;
    public static final double BASE_FETCH_WEIGHT = 135.0;
    public static final double BASE_FISH_WEIGHT = 80.0;
    public static final double BASE_PICKUP_WEIGHT = 60.0;
    public static final double BASE_WAIT_WEIGHT = 10.0;

    /** Ticks between work checks while a fisher is idling near the shed (15 seconds = 300 ticks). */
    public static final int IDLE_WORK_RECHECK_TICKS = 300;
    /** Base container transfer duration in ticks (shared cadence with Farmer). */
    public static final int TRANSFER_BASE_TICKS = FarmerUtility.TRANSFER_BASE_TICKS;
    /** PROVISIONAL: base hunger exhaustion per completed fishing cast/reel cycle. */
    public static final float FISH_CAST_EXHAUSTION = 0.03F;

    /** Vanilla minimum & maximum ticks until lure in {@code FishingHook.catchingFish}. */
    public static final int VANILLA_LURE_MIN_TICKS = 100;
    public static final int VANILLA_LURE_MAX_TICKS = 600;
    /** Minimum clamped scaled lure wait ticks so Lure III + Mastered fishers still visibly cast & wait briefly. */
    public static final int MIN_SCALED_LURE_TICKS = 20;
    /** Upper safety cap on scaled lure wait ticks for tiny 10-block waters + unskilled workers. */
    public static final int MAX_SCALED_LURE_TICKS = 6_000;

    /** Exact Angling skill junk probability at skill 0.0 (50%). */
    public static final double JUNK_AT_ZERO = 0.50;
    /** Exact Angling skill treasure probability at skill 1.0 (2.5%, linear from 0% at 0.0). */
    public static final double TREASURE_AT_MASTER = 0.025;
    /** Additional treasure probability per Luck of the Sea level on enchanted rods (work fishing only). */
    public static final double TREASURE_PER_LUCK_LEVEL = 0.02;
    /** Probability split between escaped flopping fish and missed bite on a fish fumble. */
    public static final double ESCAPED_FISH_FUMBLE_SHARE = 0.50;

    /**
     * Scales fishing rate linearly with {@code WATERS} block count up to 100% vanilla rate at
     * {@value RegionRules#FISHERY_WATERS_FULL_RATE_BLOCKS} blocks+ (Bright, 2026-11-27).
     */
    public static double waterRateMultiplier(int waterBlocks) {
        if (waterBlocks <= 0) {
            return 0.0;
        }
        return Math.min(1.0, waterBlocks / (double) RegionRules.FISHERY_WATERS_FULL_RATE_BLOCKS);
    }

    /**
     * Scales a vanilla rolled {@code timeUntilLured} wait (after subtracting Lure reduction) by water-size rate,
     * fine-work trait speed, Fulfilment productivity, and Angling skill speed.
     */
    public static int scaledLureTicks(int rawVanillaTicks, int lureReductionTicks, int waterBlocks,
                                      double fineWorkSpeed, double productivity, double skillSpeedMultiplier) {
        int base = Math.max(MIN_SCALED_LURE_TICKS, rawVanillaTicks - Math.max(0, lureReductionTicks));
        double waterRate = Math.max(0.10, waterRateMultiplier(waterBlocks));
        double safeTrait = Double.isFinite(fineWorkSpeed) ? Math.max(0.25, fineWorkSpeed) : 1.0;
        double safeProd = Double.isFinite(productivity) ? clamp(productivity, 0.5, 1.0) : 1.0;
        double safeSkill = Double.isFinite(skillSpeedMultiplier) ? Math.max(0.25, skillSpeedMultiplier) : 1.0;
        double rate = waterRate * safeTrait * safeProd * safeSkill;
        int scaled = (int) Math.round(base / rate);
        return Math.max(MIN_SCALED_LURE_TICKS, Math.min(MAX_SCALED_LURE_TICKS, scaled));
    }

    /**
     * Non-linear junk probability by Angling skill {@code s} in {@code [0, 1]} (Bright, 2026-11-27):
     * {@code 0.50 * 10^(-2s)} -> exact {@code 50%} at {@code 0.0}, {@code 5%} at {@code 0.5}, {@code 0.5%} at {@code 1.0}.
     */
    public static double junkChance(double anglingLevel) {
        double s = clamp01(anglingLevel);
        return JUNK_AT_ZERO * Math.pow(0.1, 2.0 * s);
    }

    /**
     * Linear treasure probability by Angling skill {@code s} in {@code [0, 1]} (Bright, 2026-11-27):
     * {@code 0%} at {@code 0.0}, {@code 1.25%} at {@code 0.5}, {@code 2.5%} at {@code 1.0} on unenchanted rods.
     * Strictly {@code 0%} when {@code allowTreasure} is {@code false} (hobby fishing).
     */
    public static double treasureChance(double anglingLevel, boolean allowTreasure, int luckOfTheSeaLevel) {
        if (!allowTreasure) {
            return 0.0;
        }
        double s = clamp01(anglingLevel);
        double base = TREASURE_AT_MASTER * s;
        double luckBonus = luckOfTheSeaLevel > 0 ? TREASURE_PER_LUCK_LEVEL * luckOfTheSeaLevel * s : 0.0;
        return Math.min(0.45, Math.max(0.0, base + luckBonus));
    }

    /** Fish probability (remaining share after junk and treasure). */
    public static double fishChance(double anglingLevel, boolean allowTreasure, int luckOfTheSeaLevel) {
        double junk = junkChance(anglingLevel);
        double treasure = treasureChance(anglingLevel, allowTreasure, luckOfTheSeaLevel);
        return Math.max(0.0, 1.0 - junk - treasure);
    }

    /** Rolls the fishing loot category from a uniform {@code roll01} in {@code [0, 1)}. */
    public static CatchCategory rollCatchCategory(double anglingLevel, boolean allowTreasure,
                                                  int luckOfTheSeaLevel, double roll01) {
        double r = clamp01(roll01);
        double junk = junkChance(anglingLevel);
        if (r < junk) {
            return CatchCategory.JUNK;
        }
        double treasure = treasureChance(anglingLevel, allowTreasure, luckOfTheSeaLevel);
        if (r < junk + treasure) {
            return CatchCategory.TREASURE;
        }
        return CatchCategory.FISH;
    }

    /**
     * Picks the rookie Angling fumble outcome: non-fish items (e.g. junk) always miss cleanly; live fish items split
     * evenly between {@link FumbleOutcome#ESCAPED_FISH} and {@link FumbleOutcome#MISSED_BITE}.
     */
    public static FumbleOutcome pickFumbleOutcome(boolean canSpawnFishEntity, double roll01) {
        if (!canSpawnFishEntity) {
            return FumbleOutcome.MISSED_BITE;
        }
        return clamp01(roll01) < ESCAPED_FISH_FUMBLE_SHARE
                ? FumbleOutcome.ESCAPED_FISH
                : FumbleOutcome.MISSED_BITE;
    }

    /** Urgency for dumping caught fish/junk/treasure into shed storage. */
    public static double dumpUrgency(double pocketFillFraction, boolean hasFishingWork) {
        double f = clamp01(pocketFillFraction);
        if (f >= 0.999) {
            return 1.25;
        }
        double curve = f * f * f * 0.45;
        return hasFishingWork ? curve : Math.max(curve, 0.55);
    }

    /** Urgency for fetching a fishing rod from shed storage. */
    public static double fetchUrgency(boolean needsRod) {
        return needsRod ? 1.0 : 0.0;
    }

    /** Urgency for chasing down an escaped flopping fish on the dock. */
    public static double chaseFishUrgency(boolean hasEscapedFish) {
        return hasEscapedFish ? 1.0 : 0.0;
    }

    /** Urgency for fishing from a valid dock into valid waters. */
    public static double fishUrgency(boolean canFish) {
        return canFish ? 0.85 : 0.0;
    }

    /** Urgency for picking up stray fish/loot drops around the dock or shed. */
    public static double pickupUrgency(int strayCount) {
        if (strayCount <= 0) {
            return 0.0;
        }
        return clamp(0.50 + 0.45 * Math.min(1.0, strayCount / 8.0), 0.50, 0.95);
    }

    private static double clamp01(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return clamp(value, 0.0, 1.0);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private FisherUtility() {
    }
}
