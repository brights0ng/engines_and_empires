package dev.brights0ng.meteodyne;

import dev.brights0ng.paradynelib.GatedMixinPlugin;
import dev.brights0ng.paradynelib.MixinGate;

/**
 * Meteodyne's mixin config plugin (split step 1b: one mixin config per mod). Its mixins target vanilla, so they always
 * apply, except the Sodium fog include (fog overhaul, 2026-12-04), only with Sodium loaded, and Cold Sweat's wet drips
 * in the rain's colour (2026-12-05), only with Cold Sweat loaded.
 */
public final class MeteodyneMixinPlugin extends GatedMixinPlugin {

    public MeteodyneMixinPlugin() {
        super(Gates.GATE);
    }

    /** Which mixins need which mod. Kept apart from the plugin so unit tests can read it without Mixin's classes. */
    public static final class Gates {
        public static final MixinGate GATE = new MixinGate(java.util.Map.of(
                "client.SodiumShaderLoaderMixin", "sodium",
                "client.ColdSweatWetDripMixin", "cold_sweat"));
    }
}
