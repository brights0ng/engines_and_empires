// Written by Claude (M9b).
package dev.brights0ng.meteodyne.airflow;

import java.util.ArrayDeque;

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

    /** The largest box b2 runs, cells (part d takes the rest). */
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
        int[] b = {bounds[0] - box[0], bounds[1] - box[1], bounds[2] - box[2], bounds[3] - box[0],
                bounds[4] - box[1], bounds[5] - box[2]};
        return outside(nx, ny, nz, kinds, b);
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
