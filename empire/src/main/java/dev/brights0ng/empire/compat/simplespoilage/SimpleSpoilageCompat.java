// Written by Claude; Chef spoilage bridge added by Gemini.
package dev.brights0ng.empire.compat.simplespoilage;

import dev.brights0ng.empire.cook.FoodSpoilageBridge;
import dev.brights0ng.empire.sacrifice.MeatFreshnessChecks;
import net.neoforged.fml.ModList;

/** With Simple Spoilage installed, the gods judge founding meat and Chefs manage freshness/coolants through it. */
public final class SimpleSpoilageCompat {

    public static final String MODID = "simple_spoilage";

    public static void registerIfLoaded() {
        if (ModList.get().isLoaded(MODID)) {
            Hook.register();
        }
    }

    private static final class Hook {
        static void register() {
            MeatFreshnessChecks.install(new SpoilageMeatFreshness());
            FoodSpoilageBridge.install(new SpoilageChefBridge());
        }
    }

    private SimpleSpoilageCompat() {
    }
}
