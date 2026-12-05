package dev.brights0ng.meteodyne.fog;

/**
 * Ground fog as nested voxel tiers (Bright, 2026-12-04: voxel fog in the clouds' style, no volumetrics, no face
 * lattice; plan {@code claude/ground-fog-shells-plan.md}). Pure Java: the client meshes it on a worker, the tests check
 * it.
 *
 * <h2>Shape</h2>
 * A square region of voxel columns around the camera. In each column, tier {@code k} (0 = the whole fog, the last = the
 * densest core) fills the voxels from the ground up to
 * {@code ground + (top - ground) x (1 - k / tiers)}, plus a little world-anchored noise on that height. Each column's
 * tiers share their bottom and nest (a later tier never reaches above an earlier one). So valleys fill to the fog's flat
 * top, hills above it stay clear, and the fog is densest close to the ground.
 *
 * <h2>Mesh</h2>
 * Every tier is a closed surface: one quad per voxel face between a tier voxel and a voxel outside the tier (the
 * region's sides are closed too). Faces are deliberately <b>not merged</b>: the renderer sums each pixel's signed face
 * distances into the path length through each tier (back faces add, front faces subtract), which is exact only for a
 * watertight mesh. Every quad's corners sit on the voxel lattice, so each edge is shared by whole faces and a merged
 * mesh's T-junction cracks (speckles in the sum) can't happen. Quads are counter-clockwise seen from outside their tier
 * (the outward normal by the right-hand rule), so {@code gl_FrontFacing} tells entering faces from leaving ones.
 */
public final class GroundFogVolume {

    /** Receives the mesh: four vertices per quad, x and z relative to the region's origin, y world height. */
    public interface Sink {
        void vertex(float x, float y, float z, int tier);
    }

    /**
     * The tiers' voxel columns.
     *
     * @param n       columns along each side
     * @param voxel   voxel size, blocks
     * @param bottom  per column ({@code j * n + i}), the lowest fog voxel's index (y from {@code bottom * voxel})
     * @param tops    per tier, per column, the voxel index just above the tier's highest voxel ({@code <= bottom}:
     *                none here)
     */
    public record Shape(int n, int voxel, int[] bottom, int[][] tops) {

        public int tiers() {
            return tops.length;
        }

        /** Whether voxel (i, v, j) belongs to tier {@code k}; false outside the region. */
        public boolean inside(int k, int i, int v, int j) {
            if (i < 0 || j < 0 || i >= n || j >= n) {
                return false;
            }
            int c = j * n + i;
            return v >= bottom[c] && v < tops[k][c];
        }

        /** Whether this shape has any fog. */
        public boolean any() {
            for (int c = 0; c < bottom.length; c++) {
                if (tops[0][c] > bottom[c]) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * The tiers over {@code ground}.
     *
     * @param ground  the ground's height (world y of its top) per voxel column, {@code j * n + i}; NaN where unknown
     *                (no fog there). The client gives the lowest block in each voxel column, so fog never leaves a gap;
     *                voxels reaching into terrain are hidden by the renderer's depth clamp.
     * @param n       columns along each side
     * @param originX world x of the region's first column (a multiple of {@code voxel})
     * @param originZ world z likewise
     * @param voxel   voxel size, blocks
     * @param top     the fog's top, world y
     * @param tiers   how many tiers (1 or more)
     * @param noise   the most each tier's top is moved by its noise, blocks (0 for none)
     */
    public static Shape shape(double[] ground, int n, int originX, int originZ, int voxel, double top, int tiers,
                              double noise) {
        int cells = n * n;
        int[] bottom = new int[cells];
        int[][] tops = new int[tiers][cells];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int c = j * n + i;
                double g = ground[c];
                if (!Double.isFinite(g) || !(top > g)) {
                    bottom[c] = 0;
                    for (int k = 0; k < tiers; k++) {
                        tops[k][c] = 0;
                    }
                    continue;
                }
                int b = (int) Math.floor(g / voxel);
                bottom[c] = b;
                int wx = Math.floorDiv(originX, voxel) + i;
                int wz = Math.floorDiv(originZ, voxel) + j;
                int above = Integer.MAX_VALUE;
                for (int k = 0; k < tiers; k++) {
                    double h = g + (top - g) * (1 - (double) k / tiers);
                    if (noise > 0) {
                        h += noise * (2 * valueNoise(wx, wz, k) - 1);
                    }
                    int t = (int) Math.round(h / voxel);
                    t = Math.min(t, above);
                    tops[k][c] = Math.max(t, b);
                    above = tops[k][c];
                }
            }
        }
        return new Shape(n, voxel, bottom, tops);
    }

    /** Meshes every tier of {@code s} into {@code sink}; returns the number of quads. */
    public static int mesh(Shape s, Sink sink) {
        int n = s.n();
        float vs = s.voxel();
        int quads = 0;
        for (int k = 0; k < s.tiers(); k++) {
            int[] tops = s.tops()[k];
            for (int j = 0; j < n; j++) {
                for (int i = 0; i < n; i++) {
                    int c = j * n + i;
                    int b = s.bottom()[c];
                    int t = tops[c];
                    if (t <= b) {
                        continue;
                    }
                    float x0 = i * vs, x1 = x0 + vs, z0 = j * vs, z1 = z0 + vs;
                    // Top (+y) and bottom (-y): the column is one interval, so these are its only horizontal faces.
                    quad(sink, k, x0, t * vs, z0, 0, 0, vs, vs, 0, 0);
                    quad(sink, k, x0, b * vs, z0, vs, 0, 0, 0, 0, vs);
                    quads += 2;
                    // Sides: each voxel of the column that the neighbour's interval doesn't hold.
                    for (int v = b; v < t; v++) {
                        float y0 = v * vs;
                        if (!s.inside(k, i + 1, v, j)) {   // +x: u = y, v = z
                            quad(sink, k, x1, y0, z0, 0, vs, 0, 0, 0, vs);
                            quads++;
                        }
                        if (!s.inside(k, i - 1, v, j)) {   // -x: u = z, v = y
                            quad(sink, k, x0, y0, z0, 0, 0, vs, 0, vs, 0);
                            quads++;
                        }
                        if (!s.inside(k, i, v, j + 1)) {   // +z: u = x, v = y
                            quad(sink, k, x0, y0, z1, vs, 0, 0, 0, vs, 0);
                            quads++;
                        }
                        if (!s.inside(k, i, v, j - 1)) {   // -z: u = y, v = x
                            quad(sink, k, x0, y0, z0, 0, vs, 0, vs, 0, 0);
                            quads++;
                        }
                    }
                }
            }
        }
        return quads;
    }

    /** A quad at corner p with edges u and v, u x v pointing out of the tier: p, p+u, p+u+v, p+v. */
    private static void quad(Sink sink, int k, float px, float py, float pz, float ux, float uy, float uz, float vx,
                             float vy, float vz) {
        sink.vertex(px, py, pz, k);
        sink.vertex(px + ux, py + uy, pz + uz, k);
        sink.vertex(px + ux + vx, py + uy + vy, pz + uz + vz, k);
        sink.vertex(px + vx, py + vy, pz + vz, k);
    }

    /** Cells of the tops' noise, in voxel columns. */
    static final int NOISE_CELL = 4;

    /** Smooth value noise 0-1 over world voxel columns, its own for each tier; fixed in the world. */
    static double valueNoise(int wx, int wz, int tier) {
        int cx = Math.floorDiv(wx, NOISE_CELL);
        int cz = Math.floorDiv(wz, NOISE_CELL);
        double fx = smooth((wx - cx * NOISE_CELL + 0.5) / NOISE_CELL);
        double fz = smooth((wz - cz * NOISE_CELL + 0.5) / NOISE_CELL);
        double a = unit(cx, cz, tier), b = unit(cx + 1, cz, tier);
        double c = unit(cx, cz + 1, tier), d = unit(cx + 1, cz + 1, tier);
        return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fz;
    }

    private static double smooth(double t) {
        return t * t * (3 - 2 * t);
    }

    private static double unit(int x, int z, int tier) {
        long h = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL ^ (tier + 1) * 0x165667B19E3779F9L;
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        h *= 0xC4CEB9FE1A85EC53L;
        h ^= h >>> 33;
        return (h >>> 11) * 0x1.0p-53;
    }

    private GroundFogVolume() {
    }
}
