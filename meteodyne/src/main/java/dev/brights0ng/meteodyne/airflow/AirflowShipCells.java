// Written by Claude (M9b). Edited by Claude: a big ship cut into tiles, their slices, cut faces and grouping (M9d).
package dev.brights0ng.meteodyne.airflow;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import dev.brights0ng.greedyfluids.grid.CellGrid3D.Boundary;
import dev.brights0ng.greedyfluids.grid.CellGrid3D.FaceBoundary;
import dev.brights0ng.greedyfluids.grid.CellGrid3D.Side;

/**
 * Which air cells of a ship's region are OUTSIDE (GreedyFluids M9b; Bright's decisions 13 and 14): the open air around
 * and over the ship, which GreedyFluids treats as an open boundary at the background's pressure, wind and temperature,
 * rather than air it simulates.
 * <ul>
 *   <li>Every AIR cell outside the ship's block bounds is OUTSIDE.</li>
 *   <li>Inside the bounds, layer by layer from the top: a cell is sky-open if it is AIR and the cell above it is
 *       OUTSIDE (the bounds' top layer counts: above it is outside the bounds). Each 4-connected component of
 *       sky-open cells within its layer is OUTSIDE if it reaches the bounds' side edge, or if it touches no roofed fluid
 *       cell (AIR or DOOR that isn't sky-open) sideways; otherwise it is simulated (a hatch or skylight opening into a
 *       room).</li>
 * </ul>
 * So OUTSIDE is a top segment of each column. DOOR cells are never OUTSIDE and roof what's below them, so opening or
 * shutting a door never changes the set. Pure Java: the caller gives each cell's kind. The other rules of a ship's
 * region that need no game ({@link AirflowShipRegions}) are here too: its box, its wind and a save laid over a new box.
 */
public final class AirflowShipCells {

    /** The largest box run as one region, cells; a bigger one is cut into tiles (M9d, decision 6). */
    public static final int MAX_X = 64, MAX_Y = 32, MAX_Z = 64;

    /** A cell's kind as the rule sees it: air, a solid, or a door (fluid, never OUTSIDE). */
    public static final byte AIR = 0, SOLID = 1, DOOR = 2;

    /**
     * The OUTSIDE mask over a box {@code nx × ny × nz} (index {@code (y·nz + z)·nx + x}, y up). {@code b} is the ship's
     * block bounds in box cells, inclusive {x0, y0, z0, x1, y1, z1}; cells outside it should be AIR.
     */
    public static boolean[] outside(int nx, int ny, int nz, byte[] kinds, int[] b) {
        int n = nx * ny * nz;
        if (kinds.length != n) {
            throw new IllegalArgumentException("kinds: " + kinds.length + " for " + nx + "x" + ny + "x" + nz);
        }
        boolean[] out = new boolean[n];
        for (int y = 0; y < ny; y++) {
            for (int z = 0; z < nz; z++) {
                for (int x = 0; x < nx; x++) {
                    int i = (y * nz + z) * nx + x;
                    out[i] = kinds[i] == AIR && !inside(b, x, y, z);
                }
            }
        }
        int x0 = Math.max(0, b[0]), z0 = Math.max(0, b[2]), x1 = Math.min(nx - 1, b[3]), z1 = Math.min(nz - 1, b[5]);
        int y0 = Math.max(0, b[1]), y1 = Math.min(ny - 1, b[4]);
        int w = x1 - x0 + 1, d = z1 - z0 + 1;
        if (w <= 0 || d <= 0) {
            return out;
        }
        boolean[] open = new boolean[w * d];
        int[] comp = new int[w * d];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int y = y1; y >= y0; y--) {
            // Sky-open cells of this layer
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    int i = (y * nz + z) * nx + x;
                    boolean aboveOutside = y + 1 >= ny || y == b[4] || out[((y + 1) * nz + z) * nx + x];
                    open[(z - z0) * w + x - x0] = kinds[i] == AIR && aboveOutside;
                }
            }
            java.util.Arrays.fill(comp, -1);
            int next = 0;
            for (int start = 0; start < w * d; start++) {
                if (!open[start] || comp[start] >= 0) {
                    continue;
                }
                // Flood the component, noting whether it reaches the edge or touches roofed fluid sideways
                int id = next++;
                boolean edge = false, roofed = false;
                java.util.List<Integer> cells = new java.util.ArrayList<>();
                comp[start] = id;
                queue.add(start);
                while (!queue.isEmpty()) {
                    int c = queue.poll();
                    cells.add(c);
                    int cx = c % w, cz = c / w;
                    if (cx == 0 || cz == 0 || cx == w - 1 || cz == d - 1) {
                        edge = true;
                    }
                    for (int k = 0; k < 4; k++) {
                        int ax = cx + (k == 0 ? 1 : k == 1 ? -1 : 0), az = cz + (k == 2 ? 1 : k == 3 ? -1 : 0);
                        if (ax < 0 || az < 0 || ax >= w || az >= d) {
                            continue;
                        }
                        int a = az * w + ax;
                        if (open[a]) {
                            if (comp[a] < 0) {
                                comp[a] = id;
                                queue.add(a);
                            }
                        } else {
                            byte kind = kinds[(y * nz + az + z0) * nx + ax + x0];
                            roofed |= kind == AIR || kind == DOOR;
                        }
                    }
                }
                if (edge || !roofed) {
                    for (int c : cells) {
                        out[(y * nz + c / w + z0) * nx + c % w + x0] = true;
                    }
                }
            }
        }
        return out;
    }

    /**
     * The box of a ship with block bounds {@code b} (inclusive): grown by 1 on every side and rounded out to whole
     * 16³ sections. Returns {x0, y0, z0, nx, ny, nz}.
     */
    public static int[] box(int[] b) {
        int x0 = Math.floorDiv(b[0] - 1, 16) * 16, y0 = Math.floorDiv(b[1] - 1, 16) * 16;
        int z0 = Math.floorDiv(b[2] - 1, 16) * 16;
        int x1 = Math.floorDiv(b[3] + 1, 16) * 16 + 16, y1 = Math.floorDiv(b[4] + 1, 16) * 16 + 16;
        int z1 = Math.floorDiv(b[5] + 1, 16) * 16 + 16;
        return new int[] {x0, y0, z0, x1 - x0, y1 - y0, z1 - z0};
    }

    /** Whether a box ({@link #box}) is past what b2 runs. */
    public static boolean tooBig(int[] box) {
        return box[3] > MAX_X || box[4] > MAX_Y || box[5] > MAX_Z;
    }

    /** The wind {@code (wx, wz)} with its speed scaled down to at most {@code cap}, m/s; its direction kept. */
    public static double[] capWind(double wx, double wz, double cap) {
        double speed = Math.hypot(wx, wz);
        if (speed <= cap || speed == 0) {
            return new double[] {wx, wz};
        }
        double k = Math.max(0, cap) / speed;
        return new double[] {wx * k, wz * k};
    }

    /**
     * The OUTSIDE mask of a box from its sections' codes (AirflowRegionModel.Spec's section order) and the
     * ship's bounds (plot blocks, inclusive), or null if a section isn't cached.
     */
    public static boolean[] outside(int[] box, int[] bounds, AirflowSections.Codes[] codes, AirflowCells.Table table) {
        byte[] kinds = kinds(box, codes, table);
        return kinds == null ? null : outside(box, bounds, kinds);
    }

    /** The OUTSIDE mask of a box from its cells' kinds ({@link #kinds}) and the ship's bounds (plot blocks). */
    public static boolean[] outside(int[] box, int[] bounds, byte[] kinds) {
        int[] b = {bounds[0] - box[0], bounds[1] - box[1], bounds[2] - box[2], bounds[3] - box[0],
                bounds[4] - box[1], bounds[5] - box[2]};
        return outside(box[3], box[4], box[5], kinds, b);
    }

    /** Each cell's kind ({@link #AIR}, {@link #SOLID}, {@link #DOOR}) in a box from its sections' codes, or null. */
    public static byte[] kinds(int[] box, AirflowSections.Codes[] codes, AirflowCells.Table table) {
        int nx = box[3], ny = box[4], nz = box[5], nsx = nx / 16, nsz = nz / 16;
        byte[] kinds = new byte[nx * ny * nz];
        for (int c = 0; c < codes.length; c++) {
            if (codes[c] == null) {
                return null;
            }
            int i = c % nsx, k = c / nsx % nsz, j = c / (nsx * nsz);
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        AirflowCells.Kind kind = table.cell(codes[c].code(x, y, z)).kind();
                        kinds[((16 * j + y) * nz + 16 * k + z) * nx + 16 * i + x] = switch (kind) {
                            case AIR -> AIR;
                            case SOLID -> SOLID;
                            case DOOR_SHUT, DOOR_OPEN -> DOOR;
                        };
                    }
                }
            }
        }
        return kinds;
    }

    // ---- big ships (M9d, decisions 6 and 18) ----

    /**
     * The tiles a box is cut into: the world's tile grid ({@link AirflowTiles}, in plot blocks) clipped to the box, so
     * each is whole sections. {minY, maxY}: the level's build height (the tiles' vertical bands start at its floor).
     */
    public static List<int[]> tiles(int[] box, int minY, int maxY) {
        List<int[]> xs = cuts(box[0], box[0] + box[3], AirflowTiles.TX, 0);
        List<int[]> zs = cuts(box[2], box[2] + box[5], AirflowTiles.TZ, 0);
        List<int[]> ys = cuts(box[1], box[1] + box[4], AirflowTiles.TY, Math.floorMod(minY, AirflowTiles.TY));
        List<int[]> out = new ArrayList<>();
        for (int[] y : ys) {
            for (int[] z : zs) {
                for (int[] x : xs) {
                    out.add(new int[] {x[0], y[0], z[0], x[1] - x[0], y[1] - y[0], z[1] - z[0]});
                }
            }
        }
        return out;
    }

    /** [from, to) cut at multiples of {@code size} offset by {@code phase}: each piece's {start, end}. */
    private static List<int[]> cuts(int from, int to, int size, int phase) {
        List<int[]> out = new ArrayList<>();
        for (int a = from; a < to; ) {
            int end = Math.min(to, Math.floorDiv(a - phase, size) * size + phase + size);
            out.add(new int[] {a, end});
            a = end;
        }
        return out;
    }

    /** Whether each cell of a box is simulated air: not OUTSIDE and not solid (doors are fluid). */
    public static boolean[] simulated(byte[] kinds, boolean[] outside) {
        boolean[] out = new boolean[kinds.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = kinds[i] != SOLID && !outside[i];
        }
        return out;
    }

    /** The part of a whole-box array {@code whole} (over {@code w}) that lies in {@code box}, by box cell index. */
    public static boolean[] slice(boolean[] whole, int[] w, int[] box) {
        int nx = box[3], ny = box[4], nz = box[5];
        boolean[] out = new boolean[nx * ny * nz];
        for (int y = 0; y < ny; y++) {
            for (int z = 0; z < nz; z++) {
                int from = ((box[1] - w[1] + y) * w[5] + box[2] - w[2] + z) * w[3] + box[0] - w[0];
                System.arraycopy(whole, from, out, (y * nz + z) * nx, nx);
            }
        }
        return out;
    }

    /** Whether {@code box} holds any cell {@code whole} (over {@code w}) marks. */
    public static boolean any(boolean[] whole, int[] w, int[] box) {
        for (boolean b : slice(whole, w, box)) {
            if (b) {
                return true;
            }
        }
        return false;
    }

    /**
     * The conditions of a region's cut faces, where its box lies inside the ship's box {@code w} (OUTSIDE mask
     * {@code outside} over it): a side cell that is OUTSIDE needs none; one whose cell across is OUTSIDE is OPEN, as it
     * meets OUTSIDE in the uncut region; any other is EXCHANGE with the ship's region across (simulated air on both
     * sides; a solid cell's condition has no effect). Region cells.
     */
    public static List<FaceBoundary> cutFaces(boolean[] outside, int[] w, int[] box) {
        List<FaceBoundary> out = new ArrayList<>();
        int nx = box[3], ny = box[4], nz = box[5];
        for (Side side : Side.values()) {
            int a = side.axis();
            int lo = a == 0 ? box[0] : a == 1 ? box[1] : box[2], n = a == 0 ? nx : a == 1 ? ny : nz;
            int wlo = w[a], whi = w[a] + w[3 + a];
            int across = side.high() ? lo + n : lo - 1;
            if (across < wlo || across >= whi) {
                continue; // the ship's own boundary, not a cut
            }
            int edge = side.high() ? n - 1 : 0;
            for (int y = 0; y < ny; y++) {
                for (int z = 0; z < nz; z++) {
                    for (int x = 0; x < nx; x++) {
                        int[] c = {x, y, z};
                        if (c[a] != edge) {
                            continue;
                        }
                        int gx = box[0] + x - w[0], gy = box[1] + y - w[1], gz = box[2] + z - w[2];
                        if (outside[(gy * w[5] + gz) * w[3] + gx]) {
                            continue;
                        }
                        int[] g = {gx, gy, gz};
                        g[a] += side.high() ? 1 : -1;
                        boolean open = outside[(g[1] * w[5] + g[2]) * w[3] + g[0]];
                        out.add(new FaceBoundary(side, x, y, z, open ? Boundary.OPEN : Boundary.EXCHANGE));
                    }
                }
            }
        }
        return out;
    }

    /** The tile shapes merged (as {@link AirflowMerge}'s boxes): sizes in tiles along x, y, z, largest first. */
    private static final int[][] SHAPES = {
            {2, 2, 1}, {2, 1, 2}, {1, 2, 2}, {3, 1, 1}, {1, 3, 1}, {1, 1, 3}, {2, 1, 1}, {1, 2, 1}, {1, 1, 2}};

    /**
     * Decision 18 (the fixed grouping, M9d): which of a big ship's tiles run as one region, worked out once per
     * geometry. {@code tiles} are all the ship's tiles ({@link #tiles}), {@code kept} those that run (one with no
     * simulated air doesn't); {@code simulated} marks the
     * simulated air over the ship's box {@code w}. With {@link AirflowMerge.Mode#LINKED}, boxes of 2 to
     * {@link AirflowMerge#MAX_TILES} tiles whose simulated air joins across their cuts (each tile linked to the rest
     * through faces where simulated air meets simulated air); with {@link AirflowMerge.Mode#ADJACENT}, any face to
     * face; greedily, the most tiles first, then the most cell pairs linked. Returns the regions' boxes; a tile in no
     * group runs alone.
     */
    public static List<int[]> group(List<int[]> tiles, boolean[] kept, boolean[] simulated, int[] w,
                                    AirflowMerge.Mode mode) {
        int n = tiles.size();
        List<int[]> out = new ArrayList<>();
        if (mode == AirflowMerge.Mode.OFF || n < 2) {
            for (int i = 0; i < n; i++) {
                if (kept[i]) {
                    out.add(tiles.get(i).clone());
                }
            }
            return out;
        }
        // The tiles' places in the grid of cuts
        int[] xs = distinct(tiles, 0), ys = distinct(tiles, 1), zs = distinct(tiles, 2);
        int[][][] at = new int[xs.length][ys.length][zs.length];
        for (int[][] plane : at) {
            for (int[] row : plane) {
                java.util.Arrays.fill(row, -1);
            }
        }
        int[][] place = new int[n][];
        for (int i = 0; i < n; i++) {
            int[] t = tiles.get(i);
            place[i] = new int[] {indexOf(xs, t[0]), indexOf(ys, t[1]), indexOf(zs, t[2])};
            at[place[i][0]][place[i][1]][place[i][2]] = i;
        }
        // Links to the tile above each along x, y, z: simulated cell pairs across their shared face
        int[][] link = new int[n][3];
        for (int i = 0; i < n; i++) {
            for (int a = 0; a < 3; a++) {
                int[] p = place[i].clone();
                p[a]++;
                int j = p[0] < xs.length && p[1] < ys.length && p[2] < zs.length ? at[p[0]][p[1]][p[2]] : -1;
                link[i][a] = j < 0 ? -1 : pairs(simulated, w, tiles.get(i), a);
            }
        }
        boolean[] used = new boolean[n];
        for (int i = 0; i < n; i++) {
            used[i] = !kept[i]; // a tile that doesn't run joins nothing
        }
        while (true) {
            int[] best = null;
            int bestTiles = 0, bestLink = -1;
            for (int[] shape : SHAPES) {
                int count = shape[0] * shape[1] * shape[2];
                if (count > AirflowMerge.MAX_TILES || count < bestTiles) {
                    continue;
                }
                for (int i = 0; i < n; i++) {
                    int[] p = place[i];
                    int sum = boxLink(at, link, used, p, shape, mode);
                    if (sum >= 0 && (count > bestTiles || sum > bestLink)) {
                        best = new int[] {p[0], p[1], p[2], shape[0], shape[1], shape[2]};
                        bestTiles = count;
                        bestLink = sum;
                    }
                }
            }
            if (best == null) {
                break;
            }
            int[] box = null;
            for (int x = best[0]; x < best[0] + best[3]; x++) {
                for (int y = best[1]; y < best[1] + best[4]; y++) {
                    for (int z = best[2]; z < best[2] + best[5]; z++) {
                        int i = at[x][y][z];
                        used[i] = true;
                        box = box == null ? tiles.get(i).clone() : union(box, tiles.get(i));
                    }
                }
            }
            out.add(box);
        }
        for (int i = 0; i < n; i++) {
            if (!used[i]) {
                out.add(tiles.get(i).clone());
            }
        }
        return out;
    }

    /**
     * The links inside a box of tiles from {@code p} of {@code shape}: their sum, or -1 if a tile is missing or used,
     * or (LINKED) the tiles don't all join through linked faces.
     */
    private static int boxLink(int[][][] at, int[][] link, boolean[] used, int[] p, int[] shape,
                               AirflowMerge.Mode mode) {
        int[] dims = {at.length, at[0].length, at[0][0].length};
        for (int a = 0; a < 3; a++) {
            if (p[a] + shape[a] > dims[a]) {
                return -1;
            }
        }
        List<Integer> members = new ArrayList<>();
        for (int x = p[0]; x < p[0] + shape[0]; x++) {
            for (int y = p[1]; y < p[1] + shape[1]; y++) {
                for (int z = p[2]; z < p[2] + shape[2]; z++) {
                    int i = at[x][y][z];
                    if (i < 0 || used[i]) {
                        return -1;
                    }
                    members.add(i);
                }
            }
        }
        // Joined through faces inside the box: a walk over the linked (LINKED) or any (ADJACENT) faces
        int sum = 0;
        boolean[] seen = new boolean[members.size()];
        ArrayDeque<Integer> walk = new ArrayDeque<>();
        walk.add(0);
        seen[0] = true;
        int reached = 1;
        while (!walk.isEmpty()) {
            int m = walk.poll();
            int i = members.get(m);
            for (int o = 0; o < members.size(); o++) {
                int j = members.get(o);
                int l = faceLink(at, link, i, j);
                if (l < 0) {
                    continue;
                }
                if (o > m) {
                    sum += l;
                }
                boolean joined = mode == AirflowMerge.Mode.ADJACENT || l > 0;
                if (joined && !seen[o]) {
                    seen[o] = true;
                    reached++;
                    walk.add(o);
                }
            }
        }
        return reached == members.size() ? sum : -1;
    }

    /** The link between two tiles that share a face (their simulated cell pairs across it), else -1. */
    private static int faceLink(int[][][] at, int[][] link, int i, int j) {
        for (int x = 0; x < at.length; x++) {
            for (int y = 0; y < at[0].length; y++) {
                for (int z = 0; z < at[0][0].length; z++) {
                    if (at[x][y][z] != i) {
                        continue;
                    }
                    int[][] steps = {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
                    for (int a = 0; a < 3; a++) {
                        int px = x + steps[a][0], py = y + steps[a][1], pz = z + steps[a][2];
                        if (px < at.length && py < at[0].length && pz < at[0][0].length && at[px][py][pz] == j) {
                            return link[i][a];
                        }
                        int mx = x - steps[a][0], my = y - steps[a][1], mz = z - steps[a][2];
                        if (mx >= 0 && my >= 0 && mz >= 0 && at[mx][my][mz] == j) {
                            return link[j][a];
                        }
                    }
                    return -1;
                }
            }
        }
        return -1;
    }

    /** Simulated cell pairs across a tile's high face along axis {@code a} (into the tile beyond it). */
    private static int pairs(boolean[] simulated, int[] w, int[] t, int a) {
        int count = 0;
        int[] lo = {t[0] - w[0], t[1] - w[1], t[2] - w[2]}, n = {t[3], t[4], t[5]};
        int[] c = new int[3];
        int u = (a + 1) % 3, v = (a + 2) % 3;
        c[a] = lo[a] + n[a] - 1;
        if (c[a] + 1 >= w[3 + a]) {
            return 0;
        }
        for (int i = 0; i < n[u]; i++) {
            for (int j = 0; j < n[v]; j++) {
                c[u] = lo[u] + i;
                c[v] = lo[v] + j;
                int here = (c[1] * w[5] + c[2]) * w[3] + c[0];
                int[] d = c.clone();
                d[a]++;
                int there = (d[1] * w[5] + d[2]) * w[3] + d[0];
                if (simulated[here] && simulated[there]) {
                    count++;
                }
            }
        }
        return count;
    }

    private static int[] union(int[] a, int[] b) {
        int x0 = Math.min(a[0], b[0]), y0 = Math.min(a[1], b[1]), z0 = Math.min(a[2], b[2]);
        int x1 = Math.max(a[0] + a[3], b[0] + b[3]), y1 = Math.max(a[1] + a[4], b[1] + b[4]);
        int z1 = Math.max(a[2] + a[5], b[2] + b[5]);
        return new int[] {x0, y0, z0, x1 - x0, y1 - y0, z1 - z0};
    }

    private static int[] distinct(List<int[]> tiles, int a) {
        return tiles.stream().mapToInt(t -> t[a]).distinct().sorted().toArray();
    }

    private static int indexOf(int[] sorted, int v) {
        return java.util.Arrays.binarySearch(sorted, v);
    }

    /**
     * Whether box {@code b} lies across {@code side} of box {@code a}, face to face (each {x0, y0, z0, nx, ny, nz}):
     * a region of the same ship whose frame that side's EXCHANGE cells read (M9d).
     */
    public static boolean touches(int[] a, int[] b, Side side) {
        int ax = side.axis();
        if (side.high() ? b[ax] != a[ax] + a[3 + ax] : b[ax] + b[3 + ax] != a[ax]) {
            return false;
        }
        for (int i = 0; i < 3; i++) {
            if (i != ax && (b[i] >= a[i] + a[3 + i] || a[i] >= b[i] + b[3 + i])) {
                return false;
            }
        }
        return true;
    }

    /** A save's sections laid over another box (null where the save has none; null if none at all). */
    public static AirflowSaved.Section[] savedOver(AirflowSaved.Tile t, int[] box) {
        int nsx = box[3] / 16, nsy = box[4] / 16, nsz = box[5] / 16;
        AirflowSaved.Section[] out = new AirflowSaved.Section[nsx * nsy * nsz];
        boolean any = false;
        for (int j = 0; j < nsy; j++) {
            for (int k = 0; k < nsz; k++) {
                for (int i = 0; i < nsx; i++) {
                    int ti = ((box[0] - t.x0()) >> 4) + i, tj = ((box[1] - t.y0()) >> 4) + j;
                    int tk = ((box[2] - t.z0()) >> 4) + k;
                    if (ti < 0 || tj < 0 || tk < 0 || ti >= t.nsx() || tj >= t.nsy() || tk >= t.nsz()) {
                        continue;
                    }
                    AirflowSaved.Section s = t.sections()[(tj * t.nsz() + tk) * t.nsx() + ti];
                    out[(j * nsz + k) * nsx + i] = s;
                    any |= s != null;
                }
            }
        }
        return any ? out : null;
    }

    private static boolean inside(int[] b, int x, int y, int z) {
        return x >= b[0] && x <= b[3] && y >= b[1] && y <= b[4] && z >= b[2] && z <= b[5];
    }

    private AirflowShipCells() {
    }
}
