package dev.brights0ng.meteodyne.rain.client;

/**
 * The rain's colour (2026-10-09, Bright: vanilla's bright blue is unrealistic), shared by the streaks
 * ({@link LocalRainRenderer}), rain splashes (the {@code meteodyne:rain_splash_*} textures, baked from it, which
 * {@code assets/minecraft/particles/rain.json} points vanilla's rain splash at) and Cold Sweat's drips off a wet
 * player ({@code mixin/client/ColdSweatWetDripMixin}, 2026-12-05). Change the splash textures too if this changes.
 */
public final class RainColour {

    public static final int RED = 196;
    public static final int GREEN = 207;
    public static final int BLUE = 222;

    public static final float R = RED / 255f;
    public static final float G = GREEN / 255f;
    public static final float B = BLUE / 255f;

    private RainColour() {
    }
}
