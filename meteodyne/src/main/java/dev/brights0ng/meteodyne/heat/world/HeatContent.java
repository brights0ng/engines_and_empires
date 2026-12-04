// Edited by Claude: LEGACY's chunk data attachment is gone (M9f).
package dev.brights0ng.meteodyne.heat.world;

import net.neoforged.bus.api.IEventBus;

/**
 * Registers what the heat simulation adds (weather phase 8f-2): its block data maps. LEGACY's chunk data (the
 * {@code meteodyne:heat} attachment) went with it (M9f); AIRFLOW's saves are {@code AirflowContent}'s.
 */
public final class HeatContent {

    public static void register(IEventBus modEventBus) {
        modEventBus.addListener(HeatTables::register);
    }

    private HeatContent() {
    }
}
