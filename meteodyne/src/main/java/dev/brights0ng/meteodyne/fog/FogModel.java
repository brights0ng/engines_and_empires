package dev.brights0ng.meteodyne.fog;

/**
 * The fog as physics (fog overhaul, 2026-12-04, Bright: realistic and gradual, replacing vanilla's abrupt fog): every
 * source of murk is an <b>extinction</b>, how much each block of air dims what is behind it, and visibility is
 * {@link #KOSCHMIEDER} / extinction (the distance at which a dark object's contrast falls to 2%). Each source fills a
 * horizontal <b>band</b> of the air (rain and the storm's haze from the ground to the cloud base, later ground fog up to
 * its top), and what reaches the eye along a ray is {@code exp(-sum of extinction x path inside each band)}. So a cloud
 * straight overhead shows through thin ground fog but not through heavy rain falling all the way from it, and the
 * horizon goes first: the "column" the old cloud fog faked with a height weight.
 *
 * <p>Pure Java (tests, and the same numbers as {@code fog.glsl}, {@code clouds.fsh}, {@code sky_fog.fsh}).
 */
public final class FogModel {

    /** ln(1 / 0.02): visibility x extinction. */
    public static final double KOSCHMIEDER = 3.912;

    /** Rain or snow strengths the visibility tables are given at: light, moderate, heavy. */
    public static final double[] STRENGTHS = {0.15, 0.55, 1.0};

    /** An extinction too small to matter; "no fog" in the tables interpolates from this. */
    static final double FLOOR = 1e-6;

    /** The share of the fog's end over which the terrain fades to full (so chunk edges never show). */
    public static final double EDGE = 0.2;

    /**
     * A band of the air: {@code extinction} per block between world heights {@code bottom} and {@code top}.
     */
    public record Band(double extinction, double bottom, double top) {

        public static final Band NONE = new Band(0, 0, 0);

        public boolean contains(double y) {
            return extinction > 0 && y >= bottom && y < top;
        }
    }

    /** Extinction for a visibility in blocks; 0 for no fog (0 or infinite). */
    public static double extinctionFor(double visibility) {
        return visibility > 0 && Double.isFinite(visibility) ? KOSCHMIEDER / visibility : 0;
    }

    /** Visibility for an extinction, blocks; infinite for none. */
    public static double visibilityFor(double extinction) {
        return extinction > 0 ? KOSCHMIEDER / extinction : Double.POSITIVE_INFINITY;
    }

    /**
     * Extinction in rain or snow of {@code strength} (0-1) from a table of visibilities at {@link #STRENGTHS} (0 = no
     * fog there). Between the table's strengths it is interpolated in log space, so it grows by the same factor per
     * step of strength: the fog stays faint until the rain is properly heavy. Below the lightest it fades to nothing
     * as the square of the strength; above the heaviest it stays at the heaviest.
     */
    public static double precipitationExtinction(double strength, double[] visibilities) {
        if (!(strength > 0) || visibilities == null || visibilities.length < STRENGTHS.length) {
            return 0;
        }
        double s = Math.min(1, strength);
        double[] logs = new double[STRENGTHS.length];
        for (int i = 0; i < STRENGTHS.length; i++) {
            logs[i] = Math.log(Math.max(FLOOR, extinctionFor(visibilities[i])));
        }
        double ext;
        if (s <= STRENGTHS[0]) {
            double f = s / STRENGTHS[0];
            ext = Math.exp(logs[0]) * f * f;
        } else {
            int i = 1;
            while (i < STRENGTHS.length - 1 && s > STRENGTHS[i]) {
                i++;
            }
            double f = (s - STRENGTHS[i - 1]) / (STRENGTHS[i] - STRENGTHS[i - 1]);
            ext = Math.exp(logs[i - 1] + (logs[i] - logs[i - 1]) * Math.max(0, Math.min(1, f)));
        }
        return ext <= 2 * FLOOR ? 0 : ext;
    }

    /**
     * Extinction in precipitation of {@code strength}, {@code snowShare} (0-1) of the way from rain to snow: the two
     * tables' extinctions blended in log space, so crossing the rain-snow line eases between them.
     */
    public static double precipitationExtinction(double strength, double snowShare, double[] rain, double[] snow) {
        double share = Math.max(0, Math.min(1, snowShare));
        double r = precipitationExtinction(strength, rain);
        if (share <= 0) {
            return r;
        }
        double s = precipitationExtinction(strength, snow);
        if (share >= 1) {
            return s;
        }
        double lr = Math.log(Math.max(FLOOR, r));
        double ls = Math.log(Math.max(FLOOR, s));
        double ext = Math.exp(lr + (ls - lr) * share);
        return ext <= 2 * FLOOR ? 0 : ext;
    }

    /** The storm's haze at {@code darkness} (0-1): {@code d^1.5} of the extinction of {@code hazeVisibility}. */
    public static double hazeExtinction(double darkness, double hazeVisibility) {
        double d = Math.max(0, Math.min(1, darkness));
        return d * Math.sqrt(d) * extinctionFor(hazeVisibility);
    }

    /** The extinction at height {@code y}: every band it is in. */
    public static double extinctionAt(Band[] bands, double y) {
        double ext = 0;
        for (Band b : bands) {
            if (b != null && b.contains(y)) {
                ext += b.extinction();
            }
        }
        return ext;
    }

    /**
     * Optical depth along the straight line from the camera at height {@code y0} by ({@code dx}, {@code dy},
     * {@code dz}) blocks, cut off at {@code maxLength} blocks (the sky: "as far as the clouds are drawn"). For each band,
     * the line's length inside it: its length times the share of its height change that lies in the band (all of it,
     * for a level line inside the band).
     */
    public static double opticalDepth(Band[] bands, double y0, double dx, double dy, double dz, double maxLength) {
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len <= 0) {
            return 0;
        }
        if (len > maxLength) {
            double k = maxLength / len;
            dx *= k;
            dy *= k;
            dz *= k;
            len = maxLength;
        }
        double tau = 0;
        for (Band b : bands) {
            if (b == null || !(b.extinction() > 0)) {
                continue;
            }
            tau += b.extinction() * len * share(b.bottom(), b.top(), y0, dy);
        }
        return tau;
    }

    /** The share (0-1) of the line from height y0 rising by dy that lies between bottom and top. */
    static double share(double bottom, double top, double y0, double dy) {
        if (Math.abs(dy) < 1e-6) {
            return y0 >= bottom && y0 < top ? 1 : 0;
        }
        double t0 = (bottom - y0) / dy;
        double t1 = (top - y0) / dy;
        double lo = Math.max(0, Math.min(t0, t1));
        double hi = Math.min(1, Math.max(t0, t1));
        return Math.max(0, hi - lo);
    }

    /** What reaches the eye along that line, 0-1. */
    public static double transmittance(Band[] bands, double y0, double dx, double dy, double dz, double maxLength) {
        return Math.exp(-opticalDepth(bands, y0, dx, dy, dz, maxLength));
    }

    /**
     * Where the terrain fog is full for extinction {@code ext} with the game's own fog ending at {@code far}: where
     * only 0.5% gets through, or the game's end if nearer.
     */
    public static double fogEnd(double ext, double far) {
        return ext > 0 ? Math.min(far, Math.log(200) / ext) : far;
    }

    /**
     * The terrain fog's strength (0-1) at {@code distance} for extinction {@code ext} and end {@code end}, as
     * {@code fog.glsl} works it out: the exponential fog, with a fade to full over the last {@link #EDGE} of the end.
     */
    public static double terrainFog(double ext, double end, double distance) {
        double exp = 1 - Math.exp(-Math.max(0, ext) * Math.max(0, distance));
        double edge = smoothstep(end * (1 - EDGE), end, distance);
        return 1 - (1 - exp) * (1 - edge);
    }

    /**
     * The fog start that tells {@code fog.glsl} (vanilla's and Sodium's) to use the exponential fog with extinction
     * {@code ext}: {@code -(MARK + SCALE x ext)}, at or below {@link #MARK} so anything else's fog keeps vanilla's
     * linear ramp. Not merely "negative" (2026-12-05): vanilla's water fog (and lava's in spectator) starts at -8, which
     * read as extinction 8 per block and turned the water solid blue a block away.
     */
    public static float encodeStart(double ext) {
        return (float) -(MARK + SCALE * Math.max(0, ext));
    }

    /** The extinction a negative fog start stands for. */
    public static double decodeStart(float start) {
        return Math.max(0, (-start - MARK) / SCALE);
    }

    /** Whether a fog start is {@link #encodeStart}'s (as the shaders test it: {@code fogStart < -MARK + 0.5}). */
    public static boolean encoded(float start) {
        return start < -MARK + 0.5;
    }

    /** {@link #encodeStart}'s offset and scale; keep in step with {@code fog.glsl} and {@code sodium_fog.glsl}. */
    static final double MARK = 1000;
    static final double SCALE = 1000;

    static double smoothstep(double e0, double e1, double v) {
        if (e1 <= e0) {
            return v < e0 ? 0 : 1;
        }
        double t = Math.max(0, Math.min(1, (v - e0) / (e1 - e0)));
        return t * t * (3 - 2 * t);
    }

    private FogModel() {
    }
}
