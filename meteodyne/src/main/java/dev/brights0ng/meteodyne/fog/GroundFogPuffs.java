package dev.brights0ng.meteodyne.fog;

import java.util.ArrayList;
import java.util.List;

/**
 * Where the ground fog's sprites go (fog pass 2, 2026-12-04, Bright: simple billboard fog of our own, plus a thin
 * extinction layer for distance). Pure: the client renderer draws what this lays out.
 *
 * <p>Puffs sit on a world-anchored grid {@link #SPACING} blocks apart around the camera (so they stay put as it moves),
 * jittered within their cell, one or two to a cell by how deep the fog is there. Each sits on the ground under it, its
 * centre below the fog's top, and thins out toward the top so the layer's surface is soft; it breathes and sways a
 * little (fog is still air). Where the ground reaches the top, there is none: hills stand out of it.
 */
public final class GroundFogPuffs {

    /** Blocks between puffs. */
    public static final double SPACING = 6;
    /** How far from the camera puffs are laid out, blocks. */
    public static final double RADIUS = 96;
    /** The most puffs laid out. */
    public static final int MAX = 2500;
    /** A puff's opacity in the thickest fog (overlapping puffs build it up). Bright 2026-12-04: far too sparse. */
    static final double ALPHA = 0.32;
    /** Blocks of fog depth per extra layer of puffs, and the most layers. */
    static final double LAYER_DEPTH = 9;
    static final int MAX_LAYERS = 3;
    /** Over how many blocks below the top puffs thin to nothing. */
    static final double TOP_FADE = 5;

    /** The ground's height (the first air block's y) at a column, or NaN where unknown (unloaded). */
    @FunctionalInterface
    public interface Ground {
        double at(int x, int z);
    }

    /** One sprite: centre, half-size (blocks), opacity 0-1, and a turn in the view plane (radians). */
    public record Puff(double x, double y, double z, double size, double alpha, double turn) {
    }

    /**
     * The puffs around the camera at ({@code camX}, {@code camZ}) for fog of {@code density} (0-1) whose top is at
     * world y {@code top}, at {@code time} (ticks).
     */
    public static List<Puff> around(double camX, double camZ, double time, double density, double top,
                                    Ground ground) {
        List<Puff> out = new ArrayList<>();
        if (!(density > 0.01) || !Double.isFinite(top)) {
            return out;
        }
        int r = (int) Math.ceil(RADIUS / SPACING);
        int ci = (int) Math.floor(camX / SPACING);
        int ck = (int) Math.floor(camZ / SPACING);
        for (int k = ck - r; k <= ck + r && out.size() < MAX; k++) {
            for (int i = ci - r; i <= ci + r && out.size() < MAX; i++) {
                double cx = (i + 0.5) * SPACING - camX;
                double cz = (k + 0.5) * SPACING - camZ;
                if (cx * cx + cz * cz > RADIUS * RADIUS) {
                    continue;
                }
                long h = hash(i, k);
                double x = (i + unit(h, 1)) * SPACING;
                double z = (k + unit(h, 2)) * SPACING;
                double g = ground.at((int) Math.floor(x), (int) Math.floor(z));
                if (!Double.isFinite(g)) {
                    continue;
                }
                double depth = top - g;
                if (depth < 2) {
                    continue;
                }
                int layers = (int) Math.max(1, Math.min(MAX_LAYERS, Math.ceil(depth / LAYER_DEPTH)));
                for (int j = 0; j < layers; j++) {
                    double u = unit(h, 3 + j);
                    // Wide, flat-lying haze: half-sizes 8-16 blocks, smaller where the fog is shallow.
                    double size = Math.min(8 + 8 * unit(h, 5 + j), 0.6 * depth + 4);
                    double y = Math.min(g + size * 0.6 + (depth - size) * (j + u) / layers, top - 1);
                    y = Math.max(y, g + 1);
                    // Don't let a wide puff stand far out of the fog's top.
                    size = Math.min(size, 1.2 * (top - y) + 3);
                    double phase = unit(h, 7 + j) * Math.PI * 2;
                    double breathe = 0.75 + 0.25 * Math.sin(time * 0.004 + phase);
                    double toTop = smooth((top - y) / TOP_FADE);
                    double alpha = ALPHA * Math.pow(Math.min(1, density), 0.7) * breathe * toTop;
                    if (alpha <= 0.004) {
                        continue;
                    }
                    double sway = 1.5;
                    out.add(new Puff(x + sway * Math.sin(time * 0.0021 + phase), y,
                            z + sway * Math.cos(time * 0.0017 + 1.3 * phase), size, alpha,
                            phase + time * 0.0005 * (unit(h, 9) - 0.5)));
                }
            }
        }
        return out;
    }

    static long hash(int i, int k) {
        long h = (long) i * 0x9E3779B97F4A7C15L ^ (long) k * 0xC2B2AE3D27D4EB4FL ^ 0x6F67L;
        h ^= h >>> 31;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 29;
        return h;
    }

    static double unit(long h, int salt) {
        long m = h + salt * 0xD1B54A32D192ED03L;
        m ^= m >>> 33;
        m *= 0xFF51AFD7ED558CCDL;
        m ^= m >>> 33;
        return (m >>> 11) * 0x1.0p-53;
    }

    static double smooth(double t) {
        double c = t < 0 ? 0 : Math.min(1, t);
        return c * c * (3 - 2 * c);
    }

    private GroundFogPuffs() {
    }
}
