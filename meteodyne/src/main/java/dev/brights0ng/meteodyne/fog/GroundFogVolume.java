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
 * tiers share their bottom and nest (a later tier never reaches above an earlier one). So the fog is densest close to
 * the ground.
 *
 * <h2>Tops ({@link #basinTops})</h2>
 * Each column's top follows its own terrain (2026-12-05; one flat top over the region drowned lakes and left high
 * valleys clear): the local basin floor (the 20th percentile of the ground within {@value #BASIN_REACH} blocks,
 * smoothed; not the minimum, so a thin river or ravine doesn't drag it down) plus the synced depth, scaled by how
 * hollow the column lies against the ground around it. Valleys fill from their own floor
 * at any height, slopes and ridges above the floor's fog stand clear, open flats get a thin layer. Water counts as
 * ground (its surface).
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
     * The tiers over {@code ground} under one flat {@code top} (the tests' simple case).
     */
    public static Shape shape(double[] ground, int n, int originX, int originZ, int voxel, double top, int tiers,
                              double noise) {
        double[] tops = new double[n * n];
        java.util.Arrays.fill(tops, top);
        return shape(ground, n, originX, originZ, voxel, tops, tiers, noise);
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
     * @param top     the fog's top per column, world y ({@link #basinTops}); NaN or at or below the ground: none
     * @param tiers   how many tiers (1 or more)
     * @param noise   the most each tier's top is moved by its noise, blocks (0 for none); at most a third of the
     *                column's depth, so thin fog isn't torn into holes
     */
    public static Shape shape(double[] ground, int n, int originX, int originZ, int voxel, double[] top, int tiers,
                              double noise) {
        int cells = n * n;
        int[] bottom = new int[cells];
        int[][] tops = new int[tiers][cells];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int c = j * n + i;
                double g = ground[c];
                double tc = top[c];
                if (!Double.isFinite(g) || !(tc > g)) {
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
                double jitter = Math.min(noise, (tc - g) / 3);
                for (int k = 0; k < tiers; k++) {
                    double h = g + (tc - g) * (1 - (double) k / tiers);
                    if (jitter > 0) {
                        h += jitter * (2 * valueNoise(wx, wz, k) - 1);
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

    /** How far around a column its basin floor is looked for, blocks. */
    public static final double BASIN_REACH = 48;
    /** Blocks below the mean ground around at which a column counts as a full hollow (fog at its full depth). */
    public static final double BASIN_HOLLOW = 16;

    /**
     * Each column's fog top over its own terrain: {@code floor + depth x share(pool)}, where floor is the
     * {@link #FLOOR_PERCENTILE} quantile of the ground within {@link #BASIN_REACH} (box-smoothed over half that) and
     * pool how far the column lies below the mean ground
     * within the same reach, over {@link #BASIN_HOLLOW} (smoothed likewise). NaN ground is skipped; a column with no
     * known ground around gets NaN.
     *
     * @param ground per voxel column ground height, {@code j * n + i}, NaN where unknown
     * @param depth  the synced depth over a full hollow's floor, blocks
     */
    public static double[] basinTops(double[] ground, int n, int voxel, double depth) {
        return basin(ground, n, voxel, depth).top();
    }

    /** What {@link #basinTops} works from, per column: the basin floor, how hollow (0-1), and the top. */
    public record Basin(double[] floor, double[] pool, double[] top) {
    }

    /** As {@link #basinTops}, keeping the floor and hollowness for the debug command. */
    public static Basin basin(double[] ground, int n, int voxel, double depth) {
        int r = Math.max(1, (int) Math.round(BASIN_REACH / voxel));
        int half = Math.max(1, r / 2);
        double[] floor = blur(lowFilter(ground, n, r, FLOOR_PERCENTILE), n, half);
        double[] mean = blur(ground, n, r);
        double[] pool = new double[n * n];
        for (int c = 0; c < pool.length; c++) {
            double h = (mean[c] - ground[c]) / BASIN_HOLLOW;
            pool[c] = Double.isFinite(h) ? smooth(Math.max(0, Math.min(1, h))) : Double.NaN;
        }
        pool = blur(pool, n, half);
        double[] top = new double[n * n];
        for (int c = 0; c < top.length; c++) {
            double p = Double.isFinite(pool[c]) ? pool[c] : 0;
            top[c] = floor[c] + depth * dev.brights0ng.meteodyne.cloud.sim.GroundFog.depthShare(p);
        }
        return new Basin(floor, pool, top);
    }

    /**
     * Share of the ground around a column that lies at or below its basin floor (Bright 2026-12-05: a low percentile,
     * not the minimum, so a thin river, pond, ravine or cave mouth doesn't pull the fog down to it).
     */
    public static final double FLOOR_PERCENTILE = 0.2;

    /**
     * The {@code p} quantile of the finite values within {@code r} columns (a square window); NaN if none. Heights go
     * into whole-block bins (a sliding histogram along each row), so the result is a whole block.
     */
    static double[] lowFilter(double[] a, int n, int r, double p) {
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        for (double v : a) {
            if (Double.isFinite(v)) {
                lo = Math.min(lo, v);
                hi = Math.max(hi, v);
            }
        }
        double[] out = new double[n * n];
        if (!(hi >= lo)) {
            java.util.Arrays.fill(out, Double.NaN);
            return out;
        }
        int base = (int) Math.floor(lo);
        int bins = (int) Math.floor(hi) - base + 1;
        int[] bin = new int[n * n];
        for (int c = 0; c < bin.length; c++) {
            bin[c] = Double.isFinite(a[c]) ? (int) Math.floor(a[c]) - base : -1;
        }
        int[] hist = new int[bins];
        for (int j = 0; j < n; j++) {
            java.util.Arrays.fill(hist, 0);
            int count = 0;
            int j0 = Math.max(0, j - r), j1 = Math.min(n - 1, j + r);
            // The window's first columns, then slide it along the row a column at a time.
            for (int d = 0; d <= Math.min(n - 1, r); d++) {
                count += column(bin, hist, n, d, j0, j1, 1);
            }
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    if (i + r < n) {
                        count += column(bin, hist, n, i + r, j0, j1, 1);
                    }
                    if (i - r - 1 >= 0) {
                        count += column(bin, hist, n, i - r - 1, j0, j1, -1);
                    }
                }
                if (count == 0) {
                    out[j * n + i] = Double.NaN;
                    continue;
                }
                int want = Math.max(1, (int) Math.ceil(p * count));
                int seen = 0, b = 0;
                while (b < bins - 1 && (seen += hist[b]) < want) {
                    b++;
                }
                out[j * n + i] = base + b;
            }
        }
        return out;
    }

    /** Adds ({@code sign} 1) or removes (-1) column {@code i}'s rows {@code j0..j1} from the histogram; the count. */
    private static int column(int[] bin, int[] hist, int n, int i, int j0, int j1, int sign) {
        int k = 0;
        for (int j = j0; j <= j1; j++) {
            int b = bin[j * n + i];
            if (b >= 0) {
                hist[b] += sign;
                k++;
            }
        }
        return sign * k;
    }

    /** The mean of the finite values within {@code r} columns (a square window), separably; NaN if none. */
    static double[] blur(double[] a, int n, int r) {
        double[] sum = new double[n * n];
        double[] cnt = new double[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                double s = 0, k = 0;
                for (int d = Math.max(0, i - r); d <= Math.min(n - 1, i + r); d++) {
                    double v = a[j * n + d];
                    if (Double.isFinite(v)) {
                        s += v;
                        k++;
                    }
                }
                sum[j * n + i] = s;
                cnt[j * n + i] = k;
            }
        }
        double[] out = new double[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                double s = 0, k = 0;
                for (int d = Math.max(0, j - r); d <= Math.min(n - 1, j + r); d++) {
                    s += sum[d * n + i];
                    k += cnt[d * n + i];
                }
                out[j * n + i] = k > 0 ? s / k : Double.NaN;
            }
        }
        return out;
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
