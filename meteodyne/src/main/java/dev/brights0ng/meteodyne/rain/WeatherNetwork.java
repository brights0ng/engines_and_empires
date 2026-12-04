// Edited by Claude: sends only to clients that have the channel (GreedyFluids M7b b4).
package dev.brights0ng.meteodyne.rain;

import dev.brights0ng.meteodyne.Meteodyne;
import dev.brights0ng.meteodyne.climate.Temperature;
import dev.brights0ng.meteodyne.wind.WindSources;
import dev.brights0ng.paradynelib.wind.WindColumn;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Sends each player the wind and temperature around them once a second ({@link WeatherSyncPayload}), so their client
 * works out rain and snow the way the server does. Overworld only (where the pack's weather lives; sent even with the
 * pack's weather turned off, so clients learn that); it costs 25 temperature lookups per player per second.
 *
 * <p>The payload is optional, so a client without the channel (no Meteodyne, or a game test's mock player) is
 * skipped: NeoForge throws when a payload goes to a connection that never agreed to it.
 */
@EventBusSubscriber(modid = Meteodyne.MODID)
public final class WeatherNetwork {

    /** 6: the mean wind and the gusts' seed and strength (2026-12-04). 7: ground fog (fog pass 2). */
    private static final String VERSION = "7";
    private static final int INTERVAL = 20;
    /** The temperature grid: points per side and blocks between them (about 200 blocks across). */
    static final int GRID = 5;
    static final int SPACING = 48;

    @SubscribeEvent
    static void onRegisterPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(VERSION).optional();
        registrar.playToClient(WeatherSyncPayload.TYPE, WeatherSyncPayload.STREAM_CODEC,
                (payload, context) -> ClientWeather.accept(payload.toState()));
    }

    @SubscribeEvent
    static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.getGameTime() % INTERVAL != 0
                || level.players().isEmpty() || !Level.OVERWORLD.equals(level.dimension())) {
            return;
        }
        LocalWeather.tickWind(level);
        for (ServerPlayer player : level.players()) {
            if (player.connection != null && player.connection.hasChannel(WeatherSyncPayload.TYPE)) {
                PacketDistributor.sendToPlayer(player, build(level, player.getX(), player.getZ()));
            }
        }
    }

    /** The sync for a player at (x, z). */
    static WeatherSyncPayload build(ServerLevel level, double x, double z) {
        // The surface wind without gusts (the client draws them from the shared field), and the mean that carries them.
        WindColumn forced = WindSources.override();
        WindColumn w = forced != null ? forced : dev.brights0ng.meteodyne.sim.world.Atmosphere.withoutGusts(level, x, z);
        if (w == null) {
            w = WindColumn.CALM;
        }
        double[] mean = forced != null ? new double[]{forced.surfaceX(), forced.surfaceZ()}
                : dev.brights0ng.meteodyne.sim.world.Atmosphere.mean(level, x, z);
        float gusts = forced != null ? 0 : (float) WeatherConfig.gustIntensity();
        double[] drift = LocalWeather.driftWind(level, x, z);
        int sea = level.getSeaLevel();
        int ox = Math.floorDiv((int) Math.floor(x), SPACING) * SPACING - (GRID / 2) * SPACING;
        int oz = Math.floorDiv((int) Math.floor(z), SPACING) * SPACING - (GRID / 2) * SPACING;
        float[] t = new float[GRID * GRID];
        float[] h = new float[GRID * GRID];
        var field = dev.brights0ng.meteodyne.climate.Climate.field(level);
        for (int k = 0; k < GRID; k++) {
            for (int i = 0; i < GRID; i++) {
                t[k * GRID + i] = (float) Temperature.atSeaLevel(level, ox + i * SPACING, oz + k * SPACING);
                h[k * GRID + i] = (float) field.regional(ox + i * SPACING, oz + k * SPACING).humidity();
            }
        }
        var sim = dev.brights0ng.meteodyne.sim.world.WeatherSim.of(level);
        double[] nose = sim == null ? new double[]{0, 0} : sim.warmNose(x, z);
        double[] fog = groundFog(level, sim, x, z);
        return new WeatherSyncPayload(WeatherConfig.localized(), (float) w.surfaceX(), (float) w.surfaceZ(),
                (float) w.aloftX(), (float) w.aloftZ(), (float) drift[0], (float) drift[1], sea,
                (float) WeatherConfig.heightCoolingScale(),
                (float) WeatherConfig.maxHeightCooling(), ox, oz, SPACING, GRID, t, h, (float) nose[0], (float) nose[1],
                LocalWeather.forced == null ? -1 : LocalWeather.forced.ordinal(), (float) mean[0], (float) mean[1],
                dev.brights0ng.meteodyne.sim.world.Atmosphere.gustSeed(level), gusts, (float) fog[0], (float) fog[1]);
    }

    /**
     * Ground fog at (x, z) (fog pass 2): {density, top world y}. The top is the low ground around plus the fog's
     * depth, so hills above it stand clear; {0, -inf} without fog or a simulation.
     */
    public static double[] groundFog(ServerLevel level, dev.brights0ng.meteodyne.sim.world.WeatherSim sim, double x,
                              double z) {
        if (sim == null || !WeatherConfig.localized()) {
            return new double[]{0, Double.NEGATIVE_INFINITY};
        }
        var need = dev.brights0ng.meteodyne.sim.world.CloudWorld.need(level, x, z);
        if (need == null || !need.fog().any()) {
            return new double[]{0, Double.NEGATIVE_INFINITY};
        }
        double low = sim.field().lowGround(x, z);
        double ground = Double.isFinite(low) ? level.getSeaLevel() + low
                : level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                (int) Math.floor(x), (int) Math.floor(z));
        return new double[]{need.fog().density(), ground + need.fog().depth()};
    }

    private WeatherNetwork() {
    }
}
