package dev.brights0ng.meteodyne.sim.world;

import java.util.List;

import dev.brights0ng.meteodyne.sim.PressureField;
import dev.brights0ng.meteodyne.sim.WeatherSystem;
import dev.brights0ng.meteodyne.rain.WeatherConfig;
import dev.brights0ng.meteodyne.wind.GustField;
import dev.brights0ng.paradynelib.wind.WindColumn;
import net.minecraft.server.level.ServerLevel;

/**
 * The atmosphere's diagnostics in the world (phase 2 of {@code claude/weather-backbone-plan.md}): pressure and wind
 * from the weather systems and the jet ({@link PressureField}). Phase 4 adds lift, instability and the rest. Overworld
 * only; elsewhere there is no wind and normal pressure.
 *
 * <p>Reads use the systems' snapshot and season from the last systems step (perf report 2026-10-05): this is called
 * for every ship every physics tick.
 */
public final class Atmosphere {

    /**
     * The wind over (x, z), or null outside the Overworld: the systems' and jet's, storm outflow, and gusts
     * ({@link GustField}, 2026-12-04: full at the surface, half aloft).
     */
    public static WindColumn wind(ServerLevel level, double x, double z) {
        WeatherSim sim = WeatherSim.of(level);
        if (sim == null) {
            return null;
        }
        double[] w = PressureField.wind(sim.snapshot(), sim.jet(), x, z, sim.seconds(), sim.cachedSeason(), sim.seed());
        double[] f = CloudWorld.gust(level, x, z);
        double[] g = new double[3];
        GustField.at(gustSeed(level), WeatherConfig.gustIntensity(), w[0], w[1], x, z, level.getGameTime() / 20.0, g);
        return new WindColumn(cap(w[0] + f[0] + g[0]), cap(w[1] + f[1] + g[1]), w[2] + g[0] * 0.5,
                w[3] + g[1] * 0.5);
    }

    /** The wind over (x, z) without gusts (the systems', the jet's and storm outflow), or null outside the Overworld. */
    public static WindColumn withoutGusts(ServerLevel level, double x, double z) {
        WeatherSim sim = WeatherSim.of(level);
        if (sim == null) {
            return null;
        }
        double[] w = PressureField.wind(sim.snapshot(), sim.jet(), x, z, sim.seconds(), sim.cachedSeason(), sim.seed());
        // Storm outflow blows along the ground (phase 4b).
        double[] g = CloudWorld.gust(level, x, z);
        return new WindColumn(cap(w[0] + g[0]), cap(w[1] + g[1]), w[2], w[3]);
    }

    /** The mean surface wind over (x, z), m/s {x, z}: the systems' and jet's only (what carries gusts along); calm outside the Overworld. */
    public static double[] mean(ServerLevel level, double x, double z) {
        WeatherSim sim = WeatherSim.of(level);
        if (sim == null) {
            return new double[]{0, 0};
        }
        double[] w = PressureField.wind(sim.snapshot(), sim.jet(), x, z, sim.seconds(), sim.cachedSeason(), sim.seed());
        return new double[]{w[0], w[1]};
    }

    /** The gusts' seed for a level (sent to clients, so they see the same gusts). */
    public static long gustSeed(ServerLevel level) {
        return level.getSeed() * 0x2545F4914F6CDD1DL + 0x6A09E667F3BCC909L;
    }

    private static double cap(double v) {
        return Math.max(-40, Math.min(40, v));
    }

    /** The pressure at (x, z), hPa (normal outside the Overworld). */
    public static double pressure(ServerLevel level, double x, double z) {
        WeatherSim sim = WeatherSim.of(level);
        return sim == null ? PressureField.NORMAL : sim.snapshot().pressure(x, z);
    }

    /** The systems in the Overworld (empty elsewhere). */
    public static List<WeatherSystem> systems(ServerLevel level) {
        WeatherSim sim = WeatherSim.of(level);
        return sim == null ? List.of() : sim.systems();
    }

    private Atmosphere() {
    }
}
