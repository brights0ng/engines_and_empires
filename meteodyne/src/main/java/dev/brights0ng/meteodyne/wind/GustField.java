package dev.brights0ng.meteodyne.wind;

/**
 * Gusts: patches of faster and slower wind, a few tens of blocks across, carried downwind at the mean wind's speed
 * while they form and fade (Bright, 2026-12-04; {@code claude/rain-gust-field-design.md}). Real surface gusts are
 * coherent eddies of the boundary layer, swept along with the mean flow (Taylor's frozen turbulence); a "sheet" of rain
 * is one of them passing.
 *
 * <ul>
 *   <li><b>Shared:</b> a pure function of the world's seed, the time, the place and the mean wind there, so the server
 *       (ships, {@code Atmosphere.wind}) and every client (rain) see the same patches without sending them.</li>
 *   <li><b>Size:</b> two octaves of smooth value noise, about {@link #SCALE} and {@link #FINE_SCALE} blocks, so a patch
 *       fits inside the 24 blocks of drawn rain (Bright: keep them small).</li>
 *   <li><b>Carried by the wind:</b> each of two layers samples the noise at (x, z) minus the mean wind times the time
 *       since the layer was anchored; layers re-anchor every {@link #ANCHOR_SECONDS} out of step and cross-fade, so a
 *       slow change of the mean wind never tears the pattern (a single anchor at time 0 would move it by the change
 *       times the whole game's age).</li>
 *   <li><b>Strength:</b> the along-wind part's standard deviation is {@code intensity} times the mean speed (real open
 *       land is about 0.15-0.25; the pack's default is {@link #DEFAULT_INTENSITY}); the cross-wind part is
 *       {@link #CROSS} of that. Clamped at {@link #MAX_SIGMA} deviations, and the wind is never turned back: the
 *       along-wind total keeps at least {@code 1 + }{@link #MIN_ALONG} of the mean. Calm air has no gusts.</li>
 * </ul>
 * Pure Java, tested.
 */
public final class GustField {

    /** Gust strength: the along-wind gust's standard deviation over the mean wind speed (Bright, 2026-12-04: 0.6). */
    public static final double DEFAULT_INTENSITY = 0.6;
    /** The large patches' size, blocks. */
    static final double SCALE = 20;
    /** The small ones', blocks, and their weight. */
    static final double FINE_SCALE = 7;
    static final double FINE_WEIGHT = 0.45;
    /** How long a patch takes to change shape, seconds (large, small). */
    static final double EVOLVE_SECONDS = 30;
    static final double FINE_EVOLVE_SECONDS = 10;
    /** How often each layer is re-anchored, seconds. */
    static final double ANCHOR_SECONDS = 60;
    /** The cross-wind gust against the along-wind one (measured near the ground: about 0.6-0.8). */
    static final double CROSS = 0.6;
    /** The most a gust is, in standard deviations. */
    static final double MAX_SIGMA = 2.5;
    /** The most a lull takes off the along-wind speed, as a fraction of the mean (never a reversal). */
    static final double MIN_ALONG = -0.8;
    /** Mean wind below this (m/s) has no gusts. */
    static final double CALM = 0.05;
    /** The standard deviation of the raw two-octave noise (measured), so it comes out as one. */
    static final double NORM = 0.44;

    private static final long ALONG = 0x5A17E5L;
    private static final long ACROSS = 0xC0FFEEL;
    private static final long FINE = 0x0F1E5L;

    /**
     * The gust at (x, z) at time {@code seconds}, where the mean surface wind is (mx, mz) m/s, into {@code out}: the
     * gust's own {x, z} m/s (added to the mean), and {@code out[2]}, the along-wind part in standard deviations (for
     * how dense a rain sheet looks; 0 in calm air). {@code out} has at least 3 places.
     */
    public static void at(long seed, double intensity, double mx, double mz, double x, double z, double seconds,
                          double[] out) {
        double u = Math.hypot(mx, mz);
        if (u < CALM || !(intensity > 0)) {
            out[0] = out[1] = out[2] = 0;
            return;
        }
        double along = 0, across = 0, weights = 0;
        for (int layer = 0; layer < 2; layer++) {
            double shifted = seconds - layer * ANCHOR_SECONDS / 2;
            long anchor = (long) Math.floor(shifted / ANCHOR_SECONDS);
            double age = shifted - anchor * ANCHOR_SECONDS;
            double w = Math.sin(Math.PI * age / ANCHOR_SECONDS);
            w *= w;
            if (w < 1e-9) {
                continue;
            }
            long salt = mix(seed ^ (anchor * 0x9E3779B97F4A7C15L) ^ (layer + 1) * 0xBF58476D1CE4E5B9L);
            double px = x - mx * age;
            double pz = z - mz * age;
            along += w * octaves(salt ^ ALONG, px, pz, seconds);
            across += w * octaves(salt ^ ACROSS, px, pz, seconds);
            weights += w * w;
        }
        double norm = weights > 0 ? 1 / (Math.sqrt(weights) * NORM) : 0;
        double na = clamp(along * norm, MAX_SIGMA);
        double nc = clamp(across * norm, MAX_SIGMA);
        double ga = Math.max(MIN_ALONG * u, intensity * u * na);
        double gc = CROSS * intensity * u * nc;
        double ux = mx / u, uz = mz / u;
        out[0] = ux * ga - uz * gc;
        out[1] = uz * ga + ux * gc;
        out[2] = na;
    }

    private static double clamp(double v, double max) {
        return Math.max(-max, Math.min(max, v));
    }

    private static double octaves(long salt, double x, double z, double seconds) {
        return noise(salt, x / SCALE, z / SCALE, seconds / EVOLVE_SECONDS)
                + FINE_WEIGHT * noise(salt ^ FINE, x / FINE_SCALE, z / FINE_SCALE, seconds / FINE_EVOLVE_SECONDS);
    }

    /** Smooth 3D value noise, -1 to 1. */
    static double noise(long salt, double x, double y, double t) {
        long ix = (long) Math.floor(x), iy = (long) Math.floor(y), it = (long) Math.floor(t);
        double fx = fade(x - ix), fy = fade(y - iy), ft = fade(t - it);
        double v000 = lattice(salt, ix, iy, it), v100 = lattice(salt, ix + 1, iy, it);
        double v010 = lattice(salt, ix, iy + 1, it), v110 = lattice(salt, ix + 1, iy + 1, it);
        double v001 = lattice(salt, ix, iy, it + 1), v101 = lattice(salt, ix + 1, iy, it + 1);
        double v011 = lattice(salt, ix, iy + 1, it + 1), v111 = lattice(salt, ix + 1, iy + 1, it + 1);
        double a = lerp(fy, lerp(fx, v000, v100), lerp(fx, v010, v110));
        double b = lerp(fy, lerp(fx, v001, v101), lerp(fx, v011, v111));
        return lerp(ft, a, b);
    }

    private static double fade(double f) {
        return f * f * f * (f * (f * 6 - 15) + 10);
    }

    private static double lerp(double f, double a, double b) {
        return a + (b - a) * f;
    }

    private static double lattice(long salt, long x, long y, long t) {
        long h = mix(salt ^ x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ t * 0x165667B19E3779F9L);
        return (h >>> 11) * 0x1.0p-53 * 2 - 1;
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private GustField() {
    }
}
