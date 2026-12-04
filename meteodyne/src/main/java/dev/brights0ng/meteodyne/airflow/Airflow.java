// Written by Claude (GreedyFluids M7b); edited by Claude (b4: an engine override for game tests; M7e: readers; M7f f3:
// the local-air domains are gone; AIRFLOW is the default and game-test servers run LEGACY; M8a: the rule on its own,
// for the server-start game test). Edited by Claude: game-test servers run AIRFLOW (M9f, decision 10). Edited by
// Claude: LEGACY is gone, and with it the engine switch: [heat] enabled says whether the air runs (M9f).
package dev.brights0ng.meteodyne.airflow;

import dev.brights0ng.meteodyne.Meteodyne;
import dev.brights0ng.meteodyne.rain.WeatherConfig;
import net.minecraft.gametest.framework.GameTestServer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

/**
 * Whether GreedyFluids runs the air on the running server (GreedyFluids M7b; the legacy heat regions it once chose
 * between went in M9f): {@code [heat] enabled}, taken when the server starts (server configs load just before
 * {@link ServerAboutToStartEvent}) and kept for the session, so a config edit needs a restart. Off with no server. A
 * game-test server runs it whatever the config says (M9f, decision 10), with no manager of its own: its tests make
 * their own regions ({@link #useForTests} and {@code AirflowRegions.useForTests}). The readers' room offset comes from
 * {@link AirflowTemperatures#offset} (M7 part e).
 */
@EventBusSubscriber(modid = Meteodyne.MODID)
public final class Airflow {

    private static volatile boolean active;

    /** Whether GreedyFluids runs the air on the running server; any thread. */
    public static boolean active() {
        return active;
    }

    @SubscribeEvent
    static void onServerAboutToStart(ServerAboutToStartEvent event) {
        boolean gameTests = event.getServer() instanceof GameTestServer;
        active = choose(gameTests, WeatherConfig.heatEnabled());
        // Logged either way, so the log always shows whether a session ran the air.
        Meteodyne.LOGGER.info("[heat] airflow is {}{}", active ? "on" : "off ([heat] enabled is false)",
                gameTests ? " (game-test server)" : "");
    }

    /** Whether a server runs the air: always on a game-test server (M9f), else as {@code [heat] enabled} says. */
    static boolean choose(boolean gameTestServer, boolean enabled) {
        return gameTestServer || enabled;
    }

    @SubscribeEvent
    static void onServerStopped(ServerStoppedEvent event) {
        active = false;
    }

    /** Sets it mid-session, for game tests (set back in a finally). The regions start at server start alone. */
    static void useForTests(boolean on) {
        active = on;
    }

    private Airflow() {
    }
}
