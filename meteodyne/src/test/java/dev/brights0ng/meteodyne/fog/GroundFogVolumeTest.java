package dev.brights0ng.meteodyne.fog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

import org.junit.jupiter.api.Test;

/** {@link GroundFogVolume}: nested tiers over terrain, meshed watertight, so signed face distances give path lengths. */
class GroundFogVolumeTest {

    static final int N = 12;
    static final int VOXEL = 4;
    static final int OX = -24;
    static final int OZ = 16;
    static final double TOP = 84;

    /** A valley along x = 0 (ground 64 at the bottom, rising 1 block per 2 outward), with a little roughness. */
    static double[] valley(int n, int ox, int voxel, long seed) {
        SplittableRandom r = new SplittableRandom(seed);
        double[] g = new double[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                double x = ox + (i + 0.5) * voxel;
                g[j * n + i] = Math.floor(64 + Math.abs(x) / 2 + r.nextInt(3));
            }
        }
        return g;
    }

    static GroundFogVolume.Shape shape(long seed, int tiers, double noise) {
        return GroundFogVolume.shape(valley(N, OX, VOXEL, seed), N, OX, OZ, VOXEL, TOP, tiers, noise);
    }

    record Quad(float[] v, int tier) {
    }

    static List<Quad> quads(GroundFogVolume.Shape s) {
        List<Quad> out = new ArrayList<>();
        float[][] buf = new float[1][];
        int[] at = {0};
        GroundFogVolume.mesh(s, (x, y, z, tier) -> {
            if (at[0] == 0) {
                buf[0] = new float[12];
            }
            buf[0][at[0] * 3] = x;
            buf[0][at[0] * 3 + 1] = y;
            buf[0][at[0] * 3 + 2] = z;
            if (++at[0] == 4) {
                out.add(new Quad(buf[0], tier));
                at[0] = 0;
            }
        });
        return out;
    }

    @Test
    void everyTierIsClosed() {
        for (long seed = 1; seed <= 5; seed++) {
            GroundFogVolume.Shape s = shape(seed, 3, 4);
            assertTrue(s.any());
            // Closed and consistently wound: every directed edge is matched by the same edge the other way.
            Map<String, Integer> edges = new HashMap<>();
            for (Quad q : quads(s)) {
                for (int e = 0; e < 4; e++) {
                    edges.merge(q.tier + ":" + key(q.v, e) + ">" + key(q.v, (e + 1) % 4), 1, Integer::sum);
                }
            }
            int unmatched = 0;
            for (Map.Entry<String, Integer> en : edges.entrySet()) {
                String[] parts = en.getKey().split("[:>]");
                String back = parts[0] + ":" + parts[2] + ">" + parts[1];
                if (!en.getValue().equals(edges.get(back))) {
                    unmatched++;
                }
            }
            assertEquals(0, unmatched, "seed " + seed + ": unmatched edges");
        }
    }

    private static String key(float[] v, int i) {
        return v[i * 3] + "," + v[i * 3 + 1] + "," + v[i * 3 + 2];
    }

    /**
     * What the renderer computes: per tier, the sum over the faces a ray meets of +distance (leaving) or -distance
     * (entering), each distance cut at the scene's depth. It must equal the ray's length inside the tier.
     */
    @Test
    void signedFaceDistancesArePathLengths() {
        GroundFogVolume.Shape s = shape(7, 3, 4);
        List<Quad> quads = quads(s);
        SplittableRandom r = new SplittableRandom(42);
        double span = N * VOXEL;
        int inside = 0;
        for (int ray = 0; ray < 150; ray++) {
            double px = r.nextDouble(-8, span + 8), pz = r.nextDouble(-8, span + 8);
            // Some from inside the fog (eye level in the valley), some from above, some level with the top.
            double py = switch (ray % 3) {
                case 0 -> r.nextDouble(66, 80);
                case 1 -> r.nextDouble(90, 130);
                default -> r.nextDouble(80, 88);
            };
            double dx = r.nextGaussian(), dy = r.nextGaussian() * 0.5, dz = r.nextGaussian();
            double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
            dx /= l;
            dy /= l;
            dz /= l;
            double scene = r.nextDouble(5, 120);
            for (int k = 0; k < s.tiers(); k++) {
                double sum = 0;
                for (Quad q : quads) {
                    if (q.tier == k) {
                        sum += signed(q.v, px, py, pz, dx, dy, dz, scene);
                    }
                }
                double marched = march(s, k, px, py, pz, dx, dy, dz, scene);
                if (marched > 0) {
                    inside++;
                }
                assertEquals(marched, sum, 0.02, "ray " + ray + " tier " + k);
            }
        }
        assertTrue(inside > 40, "too few rays went through fog: " + inside);
    }

    /** The ray's signed distance to quad {@code v}, cut at {@code max}; 0 if it misses or the face is behind. */
    static double signed(float[] v, double px, double py, double pz, double dx, double dy, double dz, double max) {
        double ax = v[3] - v[0], ay = v[4] - v[1], az = v[5] - v[2];
        double bx = v[9] - v[0], by = v[10] - v[1], bz = v[11] - v[2];
        double nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        double dn = dx * nx + dy * ny + dz * nz;
        if (Math.abs(dn) < 1e-12) {
            return 0;
        }
        double t = ((v[0] - px) * nx + (v[1] - py) * ny + (v[2] - pz) * nz) / dn;
        if (t <= 0) {
            return 0;
        }
        double hx = px + dx * t, hy = py + dy * t, hz = pz + dz * t;
        double minX = Math.min(Math.min(v[0], v[3]), Math.min(v[6], v[9]));
        double maxX = Math.max(Math.max(v[0], v[3]), Math.max(v[6], v[9]));
        double minY = Math.min(Math.min(v[1], v[4]), Math.min(v[7], v[10]));
        double maxY = Math.max(Math.max(v[1], v[4]), Math.max(v[7], v[10]));
        double minZ = Math.min(Math.min(v[2], v[5]), Math.min(v[8], v[11]));
        double maxZ = Math.max(Math.max(v[2], v[5]), Math.max(v[8], v[11]));
        double eps = 1e-9;
        if (hx < minX - eps || hx > maxX + eps || hy < minY - eps || hy > maxY + eps || hz < minZ - eps
                || hz > maxZ + eps) {
            return 0;
        }
        double d = Math.min(t, max);
        return dn > 0 ? d : -d;
    }

    /** The ray's length inside tier {@code k} up to {@code max}, by small steps. */
    static double march(GroundFogVolume.Shape s, int k, double px, double py, double pz, double dx, double dy, double dz,
                        double max) {
        double step = 0.002;
        double in = 0;
        for (double t = step / 2; t < max; t += step) {
            int i = (int) Math.floor((px + dx * t) / VOXEL);
            int v = (int) Math.floor((py + dy * t) / VOXEL);
            int j = (int) Math.floor((pz + dz * t) / VOXEL);
            if (s.inside(k, i, v, j)) {
                in += step;
            }
        }
        return in;
    }

    @Test
    void tiersNestAndStayBetweenGroundAndTop() {
        double noise = 4;
        GroundFogVolume.Shape s = shape(3, 3, noise);
        double[] ground = valley(N, OX, VOXEL, 3);
        boolean thinner = false;
        for (int c = 0; c < N * N; c++) {
            int b = s.bottom()[c];
            for (int k = 0; k < 3; k++) {
                int t = s.tops()[k][c];
                assertTrue(t >= b || t == 0);
                if (t > b) {
                    assertTrue(b * VOXEL <= ground[c] && ground[c] < (b + 1) * VOXEL, "bottom holds the ground");
                    assertTrue(t * VOXEL <= TOP + noise + VOXEL / 2.0, "tier " + k + " above the top");
                }
                if (k > 0) {
                    assertTrue(s.tops()[k][c] <= s.tops()[k - 1][c], "tier " + k + " reaches out of tier " + (k - 1));
                }
            }
            if (s.tops()[2][c] < s.tops()[0][c]) {
                thinner = true;
            }
        }
        assertTrue(thinner, "the core should be lower than the whole fog somewhere");
    }

    @Test
    void hillsAboveTheTopAndUnknownGroundStayClear() {
        double[] g = new double[4];
        g[0] = 70;
        g[1] = 90;
        g[2] = Double.NaN;
        g[3] = TOP;
        GroundFogVolume.Shape s = GroundFogVolume.shape(g, 2, 0, 0, VOXEL, TOP, 2, 0);
        assertTrue(s.tops()[0][0] > s.bottom()[0], "valley column has fog");
        for (int c = 1; c < 4; c++) {
            for (int k = 0; k < 2; k++) {
                assertFalse(s.tops()[k][c] > s.bottom()[c], "column " + c + " should be clear");
            }
        }
    }

    @Test
    void noiseIsFixedInTheWorld() {
        int n = 16;
        double[] flat = new double[n * n];
        java.util.Arrays.fill(flat, 60);
        GroundFogVolume.Shape a = GroundFogVolume.shape(flat, n, 0, 0, VOXEL, TOP, 3, 6);
        GroundFogVolume.Shape b = GroundFogVolume.shape(flat, n, 5 * VOXEL, -3 * VOXEL, VOXEL, TOP, 3, 6);
        boolean varies = false;
        for (int j = 0; j < n - 3; j++) {
            for (int i = 0; i < n - 5; i++) {
                for (int k = 0; k < 3; k++) {
                    // a's column (i + 5, j) and b's column (i, j + 3) are the same world column.
                    assertEquals(a.tops()[k][j * n + i + 5], b.tops()[k][(j + 3) * n + i]);
                }
                if (a.tops()[0][j * n + i] != a.tops()[0][j * n + i + 1]) {
                    varies = true;
                }
            }
        }
        assertTrue(varies, "the noise should move the top somewhere");
    }

    @Test
    void noFogNoQuads() {
        double[] g = new double[9];
        java.util.Arrays.fill(g, 100);
        GroundFogVolume.Shape s = GroundFogVolume.shape(g, 3, 0, 0, VOXEL, TOP, 3, 2);
        assertFalse(s.any());
        assertEquals(0, GroundFogVolume.mesh(s, (x, y, z, t) -> { }));
    }

    /**
     * A strip of terrain along x (the same along z), 96 columns of 4 blocks: a high valley (floor y 120) at x 32, a
     * ridge (y 150) over x 64-112, a lake basin (water y 62) at x 144, then an open plain (y 70) from x 176.
     */
    static double basinGround(double x) {
        if (x < 64) {
            return 120 + 0.8 * Math.abs(x - 32);
        }
        if (x < 112) {
            return 150;
        }
        if (x < 176) {
            return 62 + 1.2 * Math.max(0, Math.abs(x - 144) - 12);
        }
        return 70;
    }

    static final int BN = 96;

    static double[] basinStrip() {
        double[] g = new double[BN * BN];
        for (int j = 0; j < BN; j++) {
            for (int i = 0; i < BN; i++) {
                g[j * BN + i] = basinGround((i + 0.5) * VOXEL);
            }
        }
        return g;
    }

    static int col(double x) {
        return (BN / 2) * BN + (int) (x / VOXEL);
    }

    /** Bright 2026-12-05: fog follows each basin's own floor, so lakes don't drown and high valleys fog too. */
    @Test
    void basinTopsFollowTheTerrain() {
        double[] g = basinStrip();
        double depth = 16;
        double[] top = GroundFogVolume.basinTops(g, BN, VOXEL, depth);
        GroundFogVolume.Shape s = GroundFogVolume.shape(g, BN, 0, 0, VOXEL, top, 3, 0);
        int valley = col(32), ridge = col(88), lake = col(144), plain = col(320);
        System.out.printf("basin tops: valley %.1f over %.1f, ridge %.1f over %.1f, lake %.1f over %.1f, "
                        + "plain %.1f over %.1f%n", top[valley], g[valley], top[ridge], g[ridge], top[lake], g[lake],
                top[plain], g[plain]);
        // The high valley fogs from its own floor.
        assertTrue(top[valley] - g[valley] >= 6, "high valley fog depth " + (top[valley] - g[valley]));
        assertTrue(s.tops()[0][valley] > s.bottom()[valley], "high valley has fog voxels");
        // The lake fogs over its water, but stays shallow: no flat level drowning it.
        assertTrue(top[lake] - g[lake] >= 6, "lake fog depth " + (top[lake] - g[lake]));
        assertTrue(top[lake] <= g[lake] + depth + 1, "lake fog no deeper than the depth: " + top[lake]);
        // The ridge between them stands clear.
        assertFalse(s.tops()[0][ridge] > s.bottom()[ridge], "ridge clear, top " + top[ridge]);
        // The open plain gets thin fog, thinner than the hollows'.
        double flat = top[plain] - g[plain];
        assertTrue(flat > 0.2 * depth && flat < 0.45 * depth, "plain fog depth " + flat);
        assertTrue(flat < top[lake] - g[lake] && flat < top[valley] - g[valley]);
    }

    @Test
    void basinTopsSkipUnknownGround() {
        double[] g = basinStrip();
        for (int j = 0; j < BN; j++) {
            for (int i = 0; i < 10; i++) {
                g[j * BN + i] = Double.NaN;
            }
        }
        double[] top = GroundFogVolume.basinTops(g, BN, VOXEL, 16);
        assertTrue(Double.isFinite(top[col(32)]), "a column next to unknown ground still gets a top");
        double[] none = new double[16];
        java.util.Arrays.fill(none, Double.NaN);
        double[] t = GroundFogVolume.basinTops(none, 4, VOXEL, 16);
        assertFalse(GroundFogVolume.shape(none, 4, 0, 0, VOXEL, t, 3, 2).any(), "no ground, no fog");
    }

    /** Bright 2026-12-05: a thin river at sea level doesn't set the floor for the plain around it. */
    @Test
    void aThinRiverDoesNotPullTheFloorDown() {
        int n = 64;
        double[] g = new double[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                g[j * n + i] = (i == 30 || i == 31) ? 62 : 72;   // an 8-block river across a plain at y 72
            }
        }
        GroundFogVolume.Basin b = GroundFogVolume.basin(g, n, VOXEL, 16);
        int bank = 32 * n + 36;
        System.out.printf("river: floor %.1f, top %.1f over the bank at %.0f%n", b.floor()[bank], b.top()[bank],
                g[bank]);
        assertEquals(72, b.floor()[bank], 0.5, "the plain's floor is the plain");
        assertTrue(b.top()[bank] > 74, "the bank keeps its fog: " + b.top()[bank]);
    }

    @Test
    void lowFilterIsAQuantile() {
        int n = 5;
        double[] a = new double[n * n];
        for (int c = 0; c < a.length; c++) {
            a[c] = c;   // 0..24
        }
        a[7] = Double.NaN;
        double[] q = GroundFogVolume.lowFilter(a, n, 10, 0.2);
        // 24 finite values; the 5th smallest (ceil(0.2 x 24)) is 4.
        for (double v : q) {
            assertEquals(4, v, 1e-9);
        }
        double[] m = GroundFogVolume.lowFilter(a, n, 1, 0.0);
        assertEquals(0, m[0], 1e-9, "p 0 is the minimum");
        assertEquals(18, m[4 * n + 4], 1e-9, "the corner's window is rows 3-4, columns 3-4: 18, 19, 23, 24");
    }
}
