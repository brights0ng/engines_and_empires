// Written by Gemini.
package dev.brights0ng.empire.rules;

/**
 * Pure constants and arithmetic for Empire regions and {@link RegionType#HOME} housing.
 */
public final class RegionRules {

    /** Maximum interior block volume for a {@code HOME} region (D4, D5). */
    public static final int HOME_MAX_BLOCKS = 500;
    /** Minimum interior block volume for a {@code HOME} region (D5). */
    public static final int HOME_MIN_BLOCKS = 50;
    /** Minimum interior height in blocks for a {@code HOME} region (D5). */
    public static final int HOME_MIN_HEIGHT = 2;
    /** Maximum citizen capacity for a single {@code HOME} region (D6). */
    public static final int HOME_MAX_CAPACITY = 4;
    /** Maximum block count for a single {@code FARM} shed room. */
    public static final int FARM_SHED_MAX_BLOCKS = 500;
    /** Maximum block count for a single {@code FARM} field room. */
    public static final int FARM_FIELD_MAX_BLOCKS = 5000;
    /** PROVISIONAL: maximum assigned farmers per {@code FARM} region (Bright, 2026-11-25). */
    public static final int FARM_MAX_WORKERS = 1;
    /** Maximum block count for a single {@code FISHERY} shed room. */
    public static final int FISHERY_SHED_MAX_BLOCKS = 500;
    /** Maximum block count for a single {@code FISHERY} dock room (Bright, 2026-11-27). */
    public static final int FISHERY_DOCK_MAX_BLOCKS = 500;
    /** Minimum valid sky-exposed water blocks for a {@code FISHERY} waters room (Bright, 2026-11-27). */
    public static final int FISHERY_WATERS_MIN_BLOCKS = 10;
    /** Maximum water blocks selected per {@code FISHERY} waters room (Bright, 2026-11-27). */
    public static final int FISHERY_WATERS_MAX_BLOCKS = 5000;
    /** Maximum distance in blocks from a {@code DOCK} block when collecting {@code WATERS} (Bright, 2026-11-27). */
    public static final int FISHERY_WATERS_RADIUS = 10;
    /** {@code WATERS} block count at which fishing reaches 100% vanilla catch rate (Bright, 2026-11-27). */
    public static final int FISHERY_WATERS_FULL_RATE_BLOCKS = 100;
    /** PROVISIONAL: maximum assigned fishers per {@code FISHERY} region (Bright, 2026-11-27). */
    public static final int FISHERY_MAX_WORKERS = 1;
    /** Safety flood-fill cap per {@code COOKHOUSE} room (no minimum volume or height requirement; Bright, 2026-11-28). */
    public static final int COOKHOUSE_ROOM_MAX_BLOCKS = 500;
    /** PROVISIONAL: maximum assigned chefs per {@code COOKHOUSE} region (Bright, 2026-11-28). */
    public static final int COOKHOUSE_MAX_WORKERS = 1;
    /** Ticks an invalid {@link RegionOrigin#AUTO} region persists before automatic deletion (3 MC days, D7). */
    public static final long INVALID_AUTO_DELETE_TICKS = 72_000L;

    /** Maximum number of workers that may be assigned to a region of {@code type} ({@code 0} for non-workplaces). */
    public static int workerCapacity(RegionType type) {
        if (type == null) {
            return 0;
        }
        return switch (type) {
            case FARM -> FARM_MAX_WORKERS;
            case FISHERY -> FISHERY_MAX_WORKERS;
            case COOKHOUSE -> COOKHOUSE_MAX_WORKERS;
            case HOME -> 0;
        };
    }

    /**
     * Citizen capacity of a {@code HOME} region by interior block count (D6):
     * {@code < 50 -> 0}, {@code 50..74 -> 1}, {@code 75..99 -> 2}, {@code 100..124 -> 3}, {@code 125+ -> 4}.
     */
    public static int homeCapacity(int blockCount) {
        if (blockCount < HOME_MIN_BLOCKS) {
            return 0;
        }
        return Math.min(HOME_MAX_CAPACITY, (blockCount - 25) / 25);
    }

    /**
     * Whether a region should be automatically deleted at {@code gameTime} (D7).
     * Only invalid {@link RegionOrigin#AUTO} regions that have stayed invalid for at least
     * {@link #INVALID_AUTO_DELETE_TICKS} are auto-deleted; {@link RegionOrigin#MANUAL} regions never auto-delete.
     */
    public static boolean shouldAutoDelete(RegionOrigin origin, boolean valid, long invalidSinceGameTime, long gameTime) {
        return origin == RegionOrigin.AUTO
                && !valid
                && invalidSinceGameTime >= 0L
                && (gameTime - invalidSinceGameTime) >= INVALID_AUTO_DELETE_TICKS;
    }

    private RegionRules() {
    }
}
