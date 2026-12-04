package dev.brights0ng.meteodyne.rain;

import dev.brights0ng.meteodyne.climate.Temperature;

/**
 * The wind and temperature around this client's player, as the server last sent them ({@link WeatherSyncPayload}).
 * Plain static state (no Minecraft classes), so the shared query can read it and tests can set it.
 *
 * <p>Two winds, both steady (Bright, 2026-10-04: rain shafts swung with every gust):
 * <ul>
 *   <li><b>Drift</b> ({@link #windX}): the server's wind averaged over the rain's fall ({@link WindAverage}), so the
 *       client's wet patch matches the server's; eased toward each sync over {@link #WIND_EASE_TICKS}.</li>
 *   <li><b>Lean</b> ({@link #slant()}): the mean surface wind averaged over 15 s with a capped rate of change, and its
 *       history, so changes bend only new rain ({@link RainSlant}).</li>
 *   <li><b>Gusts</b> (2026-12-04): the shared gust field ({@link #gust}), carried by the mean wind eased over
 *       {@link #MEAN_EASE_TICKS}, and storm outflow ({@link #front}), the synced surface wind less the mean, eased over
 *       only {@link #FRONT_EASE_TICKS} so a storm's arrival swings the rain (Bright: it skips the lean's smoothing).</li>
 * </ul>
 */
public final class ClientWeather {

    public static final double WIND_EASE_TICKS = 60;
    public static final double MEAN_EASE_TICKS = 40;
    public static final double FRONT_EASE_TICKS = 20;

    /** What the last sync said; see {@link WeatherSyncPayload} for the fields. */
    public record State(boolean localized, double surfaceX, double surfaceZ, double aloftX, double aloftZ, double driftX,
                        double driftZ, int seaLevel, double coolingScale, double maxCooling, int originX, int originZ,
                        int spacing, int size, float[] temperatures, float[] humidities, double noseMelt,
                        double noseCold, int forced, double meanX, double meanZ, long gustSeed,
                        double gustIntensity, double fogDensity, double fogTop) {

        /** Without ground fog. */
        public State(boolean localized, double surfaceX, double surfaceZ, double aloftX, double aloftZ,
                     double driftX, double driftZ, int seaLevel, double coolingScale, double maxCooling, int originX,
                     int originZ, int spacing, int size, float[] temperatures, float[] humidities, double noseMelt,
                     double noseCold, int forced, double meanX, double meanZ, long gustSeed, double gustIntensity) {
            this(localized, surfaceX, surfaceZ, aloftX, aloftZ, driftX, driftZ, seaLevel, coolingScale, maxCooling,
                    originX, originZ, spacing, size, temperatures, humidities, noseMelt, noseCold, forced, meanX, meanZ,
                    gustSeed, gustIntensity, 0, Double.NEGATIVE_INFINITY);
        }
    }

    private static volatile State last;
    /** The eased drift wind: x, z (m/s). */
    private static final double[] wind = new double[2];
    private static boolean windSet;
    /** The eased mean wind (carries the gusts) and storm outflow: x, z (m/s). */
    private static final double[] mean = new double[2];
    private static final double[] front = new double[2];
    private static final RainSlant SLANT = new RainSlant();

    public static void accept(State state) {
        last = state;
        if (!windSet && state != null) {
            wind[0] = state.driftX();
            wind[1] = state.driftZ();
            mean[0] = state.meanX();
            mean[1] = state.meanZ();
            front[0] = state.surfaceX() - state.meanX();
            front[1] = state.surfaceZ() - state.meanZ();
            windSet = true;
        }
    }

    public static void clear() {
        last = null;
        windSet = false;
        java.util.Arrays.fill(wind, 0);
        java.util.Arrays.fill(mean, 0);
        java.util.Arrays.fill(front, 0);
        SLANT.reset();
    }

    /** Eases the drift wind toward the last sync and steps the lean. Once per client tick. */
    public static void tick() {
        State p = last;
        if (p == null) {
            return;
        }
        double a = 1 - Math.exp(-1 / WIND_EASE_TICKS);
        wind[0] += (p.driftX() - wind[0]) * a;
        wind[1] += (p.driftZ() - wind[1]) * a;
        double m = 1 - Math.exp(-1 / MEAN_EASE_TICKS);
        mean[0] += (p.meanX() - mean[0]) * m;
        mean[1] += (p.meanZ() - mean[1]) * m;
        double f = 1 - Math.exp(-1 / FRONT_EASE_TICKS);
        front[0] += (p.surfaceX() - p.meanX() - front[0]) * f;
        front[1] += (p.surfaceZ() - p.meanZ() - front[1]) * f;
        SLANT.step(p.meanX(), p.meanZ());
    }

    /**
     * The gust at (x, z) at time {@code seconds} (game ticks / 20), into {@code out} {x, z, along-wind deviations}, as
     * the server has it ({@code GustField}); none before the first sync.
     */
    public static void gust(double x, double z, double seconds, double[] out) {
        State p = last;
        if (p == null) {
            out[0] = out[1] = out[2] = 0;
            return;
        }
        dev.brights0ng.meteodyne.wind.GustField.at(p.gustSeed(), p.gustIntensity(), mean[0], mean[1], x, z, seconds,
                out);
    }

    /** Storm outflow at the player (eased), m/s {x, z}: blows across the whole drawn rain at once. */
    public static double frontX() {
        return front[0];
    }

    public static double frontZ() {
        return front[1];
    }

    /** Whether the pack's rain model is on (true until the server says otherwise). */
    public static boolean localized() {
        State p = last;
        return p == null || p.localized();
    }

    /** The wind rain drifts in (surface and aloft, averaged over its fall, from the server), m/s. */
    public static double windX() {
        return wind[0];
    }

    public static double windZ() {
        return wind[1];
    }

    /** The streaks' lean and its history (client thread only). */
    public static RainSlant slant() {
        return SLANT;
    }

    /**
     * The air temperature at (x, y, z), C: the synced sea-level grid (bilinear, clamped to its edge) plus the height
     * cooling ({@link Temperature#heightCorrection}). NaN before the first sync.
     */
    public static double temperature(double x, double y, double z) {
        State p = last;
        if (p == null || p.size() < 1) {
            return Double.NaN;
        }
        double base = grid(p, x, z);
        if (!Double.isFinite(base)) {
            return Double.NaN;
        }
        return base + Temperature.heightCorrection(p.seaLevel(), y, p.coolingScale(), p.maxCooling());
    }

    static double grid(State p, double x, double z) {
        return grid(p, p.temperatures(), x, z);
    }

    /** The region's air humidity at (x, z), 0-1 (the synced grid, bilinear); NaN before the first sync. */
    public static double humidity(double x, double z) {
        State p = last;
        if (p == null || p.size() < 1 || p.humidities() == null) {
            return Double.NaN;
        }
        return grid(p, p.humidities(), x, z);
    }

    static double grid(State p, float[] t, double x, double z) {
        int n = p.size();
        double gx = Math.max(0, Math.min(n - 1, (x - p.originX()) / (double) p.spacing()));
        double gz = Math.max(0, Math.min(n - 1, (z - p.originZ()) / (double) p.spacing()));
        int i0 = (int) Math.floor(gx), k0 = (int) Math.floor(gz);
        int i1 = Math.min(n - 1, i0 + 1), k1 = Math.min(n - 1, k0 + 1);
        double fx = gx - i0, fz = gz - k0;
        double[] v = {t[k0 * n + i0], t[k0 * n + i1], t[k1 * n + i0], t[k1 * n + i1]};
        double[] w = {(1 - fx) * (1 - fz), fx * (1 - fz), (1 - fx) * fz, fx * fz};
        double sum = 0, weight = 0;
        for (int i = 0; i < 4; i++) {
            if (Double.isFinite(v[i]) && w[i] > 0) {
                sum += v[i] * w[i];
                weight += w[i];
            }
        }
        return weight > 1e-9 ? sum / weight : Double.NaN;
    }

    /** The warm layer aloft around the player, as the server last sent it: {melt index, cold layer depth}. */
    public static double[] warmNose() {
        State p = last;
        return p == null ? new double[]{0, 0} : new double[]{p.noseMelt(), p.noseCold()};
    }

    /** The server's debug override of what falls ({@code /meteodyne weather precip}), or null. */
    public static Precip forced() {
        State p = last;
        return p == null || p.forced() < 0 || p.forced() >= Precip.values().length ? null : Precip.values()[p.forced()];
    }

    /**
     * Ground fog around the player as the server last sent it (fog pass 2): {density 0-1, top world y}; no fog before
     * the first sync.
     */
    public static double[] groundFog() {
        State p = last;
        return p == null ? new double[]{0, Double.NEGATIVE_INFINITY} : new double[]{p.fogDensity(), p.fogTop()};
    }

    private ClientWeather() {
    }
}
