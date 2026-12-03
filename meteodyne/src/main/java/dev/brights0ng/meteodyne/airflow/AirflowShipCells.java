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
 * shutting a door never changes the set. Pure Java: the caller gives each cell's kind.
 */
public final class AirflowShipCells {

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

    private static boolean inside(int[] b, int x, int y, int z) {
        return x >= b[0] && x <= b[3] && y >= b[1] && y <= b[4] && z >= b[2] && z <= b[5];
    }

    private AirflowShipCells() {
    }
}
