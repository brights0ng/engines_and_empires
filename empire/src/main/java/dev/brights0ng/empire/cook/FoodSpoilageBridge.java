// Written by Gemini.
package dev.brights0ng.empire.cook;

import java.util.Objects;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Seam for optional spoilage integration used by {@code Occupation.CHEF} (zero direct spoilage imports).
 *
 * <p>When spoilage is loaded, {@code empire.compat.simplespoilage} installs a live implementation that inspects
 * per-cohort freshness, selects the oldest non-rotting units before extraction, skips rotting ingredients, and applies
 * rookie fumble freshness degradation ({@code RIPE} / rare {@code STALE}). Without it, the default implementation
 * treats all non-rotten-flesh food as fresh and falls back to vanilla ice/snow coolants.
 */
public interface FoodSpoilageBridge {

    FoodSpoilageBridge DEFAULT = new FoodSpoilageBridge() {
    };

    /** True when the optional spoilage mod is loaded and installed into this bridge. */
    default boolean isLoaded() {
        return false;
    }

    /** Number of non-rotting units available in {@code stack} (0 if all units are rotting). */
    default int usableNonRottingCount(ItemStack stack) {
        if (stack.isEmpty() || stack.is(Items.ROTTEN_FLESH)) {
            return 0;
        }
        return stack.getCount();
    }

    /**
     * Age in ticks of the oldest non-rotting unit in {@code stack} ({@code -1} if the stack has zero usable non-rotting
     * units; {@code 0} for non-spoilable items or when spoilage is not loaded).
     */
    default long oldestNonRottingAgeTicks(ItemStack stack) {
        if (usableNonRottingCount(stack) <= 0) {
            return -1L;
        }
        return 0L;
    }

    /**
     * Selects the oldest non-rotting freshness cohort on top of {@code stack} so the next split/extract takes the oldest
     * non-rotting units first. Returns the number of consecutive units available in that cohort (or {@code 0} if none).
     */
    default int selectOldestNonRottingOnTop(ItemStack stack) {
        return usableNonRottingCount(stack);
    }

    /** Degrades a newly cooked/crafted dish to the RIPE freshness stage (rookie Culinary fumble). */
    default void degradeToRipe(ItemStack stack) {
    }

    /** Degrades a newly cooked/crafted dish to the STALE freshness stage (rare rookie Culinary fumble). */
    default void degradeToStale(ItemStack stack) {
    }

    /** True if {@code stack} is a valid coolant for ice chests (ice, packed ice, blue ice, snow blocks/layers/balls). */
    default boolean isIceChestCoolant(ItemStack stack) {
        return !stack.isEmpty() && (stack.is(Items.ICE) || stack.is(Items.PACKED_ICE) || stack.is(Items.BLUE_ICE)
                || stack.is(Items.SNOW_BLOCK) || stack.is(Items.SNOW) || stack.is(Items.SNOWBALL));
    }

    final class Holder {
        private static volatile FoodSpoilageBridge active = DEFAULT;

        private Holder() {
        }
    }

    static FoodSpoilageBridge get() {
        return Holder.active;
    }

    static void install(FoodSpoilageBridge bridge) {
        Holder.active = Objects.requireNonNull(bridge, "bridge");
    }
}
