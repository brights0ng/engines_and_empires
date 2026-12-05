package dev.brights0ng.meteodyne.fog;

/**
 * The fog's numbers, as plain fields so pure Java (the in-cloud probe, tests) can read them without the config system.
 * {@code CloudConfig} copies its {@code fog} section into these on load and whenever the file changes; tests see the
 * defaults.
 *
 * <p>Decided 2026-10-04 (Bright): visual only; inside a cloud the fog snaps on and off with the camera, at a visibility
 * by cloud type (storm clouds thickest, 5 blocks), fading out as a cloud forms or dies; storm fog follows the rain
 * falling on the camera (more rain, thicker), with snow halving visibility.
 *
 * <p>Reworked 2026-10-09 (phase 6d, Bright: continuous, driven by the cloud's darkness, not steps): the outdoor fog is
 * an extinction, how much each block of air dims what is behind it, summed from the rain or snow falling
 * and the storm's darkness overhead and around ({@link #stormHazeVisibility}). The
 * visibility, where the fog starts, and how far the fog and sky turn to the storm's colour ({@link #tint}) all follow
 * that one number smoothly, so there are no thresholds anywhere.
 *
 * <p>Overhauled 2026-12-04 (Bright: realistic, gradual, replacing vanilla's abrupt fog): the numbers are now
 * visibilities by rain and snow strength ({@link #rainVisibilities}, {@link #snowVisibilities}) and the physics is in
 * {@link FogModel} (extinction per height band, exponential fog).
 */
public final class FogTuning {

    /** Whether the pack's fog is on (and Project Atmosphere's off). */
    public static volatile boolean enabled = true;

    // ---- inside clouds: visibility in blocks (0 = no fog in that type)
    /** Cumulonimbus and nimbostratus. */
    public static volatile double stormCloudVisibility = 5;
    /** Cumulus congestus and stratus. */
    public static volatile double congestusVisibility = 8;
    /** Stratocumulus and fair-weather cumulus. */
    public static volatile double fairCloudVisibility = 12;
    /** Cirrus and cirrostratus (high and thin; 0 = none). */
    public static volatile double highCloudVisibility = 0;
    /** A cloud only just forming, or nearly gone: its visibility eases toward this as it erodes. */
    public static volatile double wispVisibility = 48;

    // ---- rain and snow (2026-12-04, Bright: light rain no fog, moderate rain a gradual fade, heavy rain ~50 blocks;
    // light snow as moderate rain, moderate snow as heavy rain, heavy snow extreme)
    /**
     * Visibility in rain at {@link FogModel#STRENGTHS} (light, moderate, heavy), blocks; 0 = no fog at that strength.
     */
    public static volatile double[] rainVisibilities = {0, 500, 50};
    /** The same for snow. */
    public static volatile double[] snowVisibilities = {500, 50, 15};
    /**
     * The rain and storm fog colour in full daylight (fog and sky), red, green, blue 0-1: a dark blue-grey (Bright,
     * 2026-10-09).
     */
    public static volatile double[] rainFogColour = {0.36, 0.41, 0.50};
    /** The snow fog colour in full daylight: a pale whitish grey with only a slight blue (Bright, 2026-10-09). */
    public static volatile double[] snowFogColour = {0.82, 0.84, 0.88};
    /** The fog colours' brightness at night, as a share of their daylight value. */
    public static volatile double rainNightBrightness = 0.05;
    /** Seconds the rain fog takes to follow changes (so the edge of a rain core doesn't pop). */
    public static volatile double rainEaseSeconds = 1.0;

    // ---- storms (phase 6d)
    /** Visibility in the darkest storm's air with nothing falling, blocks (gloom and haze under the storm). */
    public static volatile double stormHazeVisibility = 400;
    /**
     * How much fog turns the fog and sky to the storm's colour, as a visibility in blocks: at this visibility they are
     * about two-thirds of the way there, at a third of it all the way.
     */
    public static volatile double stormGreyVisibility = 300;
    /** How much darker the storm colour is under the darkest storm (0.5 = half as bright as light rain's colour). */
    public static volatile double stormDarkening = 0.5;
    /** How far a ray toward the sky counts through the fog, blocks (as far as the clouds are drawn, by default). */
    public static volatile double skyPathLength = 0;

    // ---- ground fog's voxel tiers (2026-12-04, Bright; GroundFogVolume, plan claude/ground-fog-shells-plan.md)
    /** How ground fog's tiers are drawn: modes to compare in game. */
    public enum GroundMode {
        /** Fog by the path length through each tier, summed from the tiers' faces (physical; the default). */
        PATH,
        /** Bright's idea: the highest tier a ray reaches before the terrain sets how strong the fog is. */
        MAX_TIER,
        /** The tiers' faces drawn straight onto the scene, see-through. */
        SHELLS
    }

    public static volatile GroundMode groundMode = GroundMode.PATH;
    /** How many nested tiers (1-4). */
    public static volatile int groundTiers = 3;
    /** Voxel size, blocks (2, 4 or 8). */
    public static volatile int groundVoxel = 4;
    /** The most each tier's top is moved by its noise, blocks. */
    public static volatile double groundNoise = 4;
    /** Multiplier on ground fog's thickness. */
    public static volatile double groundStrength = 1;
    /** How far around the camera ground fog is built, blocks (no further than the render distance). */
    public static volatile int groundRadius = 192;

    /** A hex colour ({@code RRGGBB}, with or without {@code #}) as red, green, blue 0-1, or {@code fallback}. */
    public static double[] parseColour(String hex, double[] fallback) {
        if (hex == null) {
            return fallback;
        }
        String s = hex.trim();
        if (s.startsWith("#")) {
            s = s.substring(1);
        }
        if (s.length() != 6) {
            return fallback;
        }
        try {
            int v = Integer.parseInt(s, 16);
            return new double[] {((v >> 16) & 0xFF) / 255.0, ((v >> 8) & 0xFF) / 255.0, (v & 0xFF) / 255.0};
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * The air's extinction, per block: rain or snow of {@code strength} ({@code snowShare} of the way to snow) plus the
     * storm's haze at {@code darkness} (0-1). Visibility is {@link FogModel#KOSCHMIEDER} over it.
     */
    public static double extinction(double strength, double snowShare, double darkness) {
        return FogModel.precipitationExtinction(strength, snowShare, rainVisibilities, snowVisibilities)
                + FogModel.hazeExtinction(darkness, stormHazeVisibility);
    }

    /**
     * How far (0-1) the fog and sky turn to the storm's colour at extinction {@code ext}: about two-thirds at the
     * visibility {@link #stormGreyVisibility}.
     */
    public static double tint(double ext) {
        return 1 - Math.exp(-Math.max(0, ext) / FogModel.KOSCHMIEDER * Math.max(1, stormGreyVisibility));
    }

    /** Visibility inside a cloud of type {@code typeId} when fully formed, blocks; 0 for no fog. */
    public static double cloudVisibility(String typeId) {
        dev.brights0ng.meteodyne.cloud.CloudType t =
                dev.brights0ng.meteodyne.cloud.CloudType.of(typeId);
        if (t == null) {
            return fairCloudVisibility;
        }
        return switch (t.fog) {
            case STORM -> stormCloudVisibility;
            case THICK -> congestusVisibility;
            case HIGH -> highCloudVisibility;
            case FAIR -> fairCloudVisibility;
        };
    }

    /**
     * Visibility inside a cloud: its type's, eased toward {@link #wispVisibility} by how unformed or eroded it is
     * ({@code thin}, 0 fully formed to 1 barely there). 0 if the type has no fog.
     */
    public static double cloudVisibility(String typeId, double thin) {
        double base = cloudVisibility(typeId);
        if (base <= 0) {
            return 0;
        }
        double t = Math.max(0, Math.min(1, thin));
        return base + (Math.max(base, wispVisibility) - base) * t;
    }

    /** Visibility in rain or snow of {@code strength} (0-1), blocks; infinite when there is no fog. */
    public static double rainVisibility(double strength, double snowShare) {
        return FogModel.visibilityFor(
                FogModel.precipitationExtinction(strength, snowShare, rainVisibilities, snowVisibilities));
    }

    private FogTuning() {
    }
}
