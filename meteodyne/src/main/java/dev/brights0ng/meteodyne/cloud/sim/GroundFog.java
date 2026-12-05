package dev.brights0ng.meteodyne.cloud.sim;

import dev.brights0ng.meteodyne.sim.SimMath;

/**
 * Radiation and valley fog (fog overhaul pass 2, 2026-12-04; replaces the "stable humid air" night stratus). Pure.
 *
 * <h2>What makes it</h2>
 * Fog forms where air next to the ground cools to saturation: clear calm nights over moist ground, thickest around
 * sunrise (the night's coldest hour), burning off soon after it ({@link #burn}: gone by 7:45, Bright 2026-12-04). The
 * rest follows from the ground humidity <i>now</i> ({@code rhNow}, which already carries the night's cooling):
 * <ul>
 *   <li><b>Saturation:</b> the ground air within a few per cent of saturation.</li>
 *   <li><b>Calm:</b> wind mixes the cooled layer away (full under 2 m/s, none from 6).</li>
 *   <li><b>Clear sky:</b> low and middle cloud stop the ground radiating its heat away.</li>
 *   <li><b>Stable air:</b> a night inversion (the diagnostics' negative excess).</li>
 *   <li><b>Hollows:</b> cold air drains into valleys, which fog first and deepest.</li>
 *   <li><b>Winter valley fog</b> (Bright: may last all day or for days): in a winter hollow, more so under a high, the
 *       cold pool traps the fog and the low sun can't mix it out, so by day it goes by the air mass's mean humidity
 *       rather than the afternoon's.</li>
 * </ul>
 *
 * <h2>Frequency</h2>
 * {@link #frequency()} (server config, Bright: 1.0 realistic, 2.0 twice as often, default 2.0) lowers the humidity fog
 * needs: each doubling by {@value #SHIFT_PER_DOUBLING}. That roughly doubles foggy hours; the climatology run can
 * calibrate it. 0 turns ground fog off.
 */
public final class GroundFog {

    /** Fog depth over the low ground, blocks (Bright 2026-12-04: 6-40). */
    public static final double MIN_DEPTH = 6;
    public static final double MAX_DEPTH = 40;
    /** Visibility inside thin and thick fog, blocks (the clients' extinction goes between them). */
    public static final double THIN_VISIBILITY = 700;
    /** Bright 2026-12-04: 15 was too thick at the camera. */
    public static final double THICK_VISIBILITY = 35;
    /** Ground humidity at which fog starts at frequency 1, and the rise over which it thickens fully. */
    static final double ONSET = 0.97;
    static final double SPAN = 0.05;
    /** How much each doubling of the frequency lowers the onset. */
    static final double SHIFT_PER_DOUBLING = 0.025;
    /** Blocks below the surrounding ground at which a spot counts as a full hollow. */
    static final double HOLLOW = 30;
    /** How much colder (as humidity) a full hollow's air is at night: cold air drains into it. */
    static final double POOL_BONUS = 0.03;
    /** Default frequency (Bright 2026-12-04). */
    public static final double DEFAULT_FREQUENCY = 2.0;

    private static volatile double frequency = DEFAULT_FREQUENCY;

    /** No fog. */
    public static final Fog NONE = new Fog(0, 0);

    /**
     * Ground fog at one spot.
     *
     * @param density how thick, 0 (none) to 1 (thickest)
     * @param depth   how far it reaches over the low ground, blocks (0 without fog)
     */
    public record Fog(double density, double depth) {

        public boolean any() {
            return density > 0.01;
        }

        /** Visibility inside it, blocks (infinite without fog). */
        public double visibility() {
            return GroundFog.visibility(density);
        }
    }

    /** Sets the frequency coefficient (the server, from its config). */
    public static void setFrequency(double f) {
        frequency = Double.isFinite(f) ? Math.max(0, f) : DEFAULT_FREQUENCY;
    }

    public static double frequency() {
        return frequency;
    }

    /** Visibility inside fog of {@code density}, blocks: log-spaced from thin to thick. */
    public static double visibility(double density) {
        if (!(density > 0.01)) {
            return Double.POSITIVE_INFINITY;
        }
        double d = Math.min(1, density);
        return THIN_VISIBILITY * Math.pow(THICK_VISIBILITY / THIN_VISIBILITY, d);
    }

    /**
     * The fog at a land spot, at the current {@link #frequency()}.
     *
     * @param rhNow      ground humidity now (with the hour's warming or cooling), 0-1.2
     * @param rhMean     ground humidity at the day's mean temperature
     * @param wind       surface wind speed, m/s
     * @param overcast   low and middle layer cloud cover, 0-1
     * @param excess     the diagnostics' instability excess, C (negative: stable)
     * @param hollow     how far the ground lies below the ground around it, blocks (0 on flats and ridges)
     * @param season     -1 midwinter to +1 midsummer
     * @param hour       the hour of the day, 0-24 (sunrise at 6)
     * @param subsidence sinking air under a high, 0-1
     */
    public static Fog of(double rhNow, double rhMean, double wind, double overcast, double excess, double hollow,
                         double season, double hour, double subsidence) {
        return of(rhNow, rhMean, wind, overcast, excess, hollow, season, hour, subsidence, frequency);
    }

    /**
     * When the sun starts to burn fog off, and how long it takes (Bright 2026-12-04: all of it gone by day time 500,
     * 6:30; sunrise is 6:00): from 5:30, as the dawn light comes, to 6:30.
     */
    static final double BURN_START = 5.5;
    static final double BURN_HOURS = 1.0;

    /**
     * How far the day's sun has burnt off fog at {@code hour}, 0-1: from 5:30 to full by 6:30, easing off again from
     * 17:00 to 19:00 so evening fog can form. Only a winter cold pool resists it.
     */
    public static double burn(double hour) {
        double h = ((hour % 24) + 24) % 24;
        return SimMath.smooth((h - BURN_START) / BURN_HOURS) * (1 - SimMath.smooth((h - 17) / 2));
    }

    /** As {@link #of(double, double, double, double, double, double, double, double, double)} at frequency {@code f}. */
    static Fog of(double rhNow, double rhMean, double wind, double overcast, double excess, double hollow,
                  double season, double hour, double subsidence, double f) {
        if (!(f > 0) || !Double.isFinite(rhNow)) {
            return NONE;
        }
        double burn = burn(hour);
        double pool = SimMath.smooth(Math.max(0, hollow) / HOLLOW);
        double calm = 1 - SimMath.smooth((wind - 2) / 4);
        double winter = SimMath.smooth(-season / 0.7);
        // The trapped cold pool: a winter hollow in calm air, more so under a high's lid.
        double trap = pool * winter * calm * (0.4 + 0.6 * SimMath.clamp01(subsidence));
        double rh = rhNow + trap * Math.max(0, rhMean - rhNow) + POOL_BONUS * pool * (1 - burn);
        double shift = Math.min(0.08, SHIFT_PER_DOUBLING * Math.log(f) / Math.log(2));
        double sat = SimMath.smooth((rh - (ONSET - shift)) / SPAN);
        double clear = 1 - SimMath.smooth((overcast - 0.3) / 0.5);
        double stable = Math.max(SimMath.smooth(-excess / 2), trap);
        double density = sat * calm * Math.max(clear, trap) * stable * (0.5 + 0.5 * pool) * (1 - burn * (1 - trap));
        if (density <= 0.01) {
            return NONE;
        }
        density = Math.min(1, density);
        double depth = MIN_DEPTH + (MAX_DEPTH - MIN_DEPTH) * density * (0.3 + 0.7 * pool);
        return new Fog(density, depth);
    }

    private GroundFog() {
    }
}
