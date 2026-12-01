// Written by Claude (M8e4: where a recorded region's lava meets its air, and what the dynamic start makes of it).
package dev.brights0ng.meteodyne.airflow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import dev.brights0ng.greedyfluids.grid.CellGrid3D;
import dev.brights0ng.greedyfluids.grid.CellType;
import dev.brights0ng.greedyfluids.region.AirFrame;
import dev.brights0ng.meteodyne.airflow.AirflowCells.Cell;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Report-only (M8e4): for the regions named in {@code -Pmeteodyne.airflowReplayRegions} of a recording
 * ({@code -Pmeteodyne.airflowReplay}), built as first built with the dynamic start on: every fixed cell (lava, magma)
 * and the fluid cells beside it, whether each is tied to the sky in the estimate (at or above its column's open height)
 * and how far over its background the estimate leaves it; the room the lava heats (the enclosed air reached from it
 * without crossing tied air) and its estimate; then plan slices around the lava: {@code #} solid, {@code L} fixed,
 * {@code .} enclosed air, {@code o} tied air, {@code d} door, each beside a map of the estimate over the background in
 * tens of °C; and each column's open height. Writes {@code build/reports/airflow-replay/lava-probe.md}. (M8e4: the
 * lava house of 2026-11-26 and 12-01 opens at +40 to +77 °C inside; its tile's mean, near its background, had been
 * misread as the room's.)
 */
@EnabledIfSystemProperty(named = "meteodyne.airflowReplay", matches = ".+")
class AirflowLavaProbeTest {
    private static final int[][] FACES = {{-1, 0, 0}, {1, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}};
    private static final String[] FACE_NAMES = {"west", "east", "below", "above", "north", "south"};

    @Test
    void probe() throws IOException {
        Path file = Path.of(System.getProperty("meteodyne.airflowReplay"));
        Set<Integer> only = new HashSet<>();
        for (String s : System.getProperty("meteodyne.airflowReplayRegions", "").split(",")) {
            if (!s.isBlank()) {
                only.add(Integer.parseInt(s.trim()));
            }
        }
        AirflowBackgroundLog.Dump dump = AirflowBackgroundLog.read(file);
        StringBuilder md = new StringBuilder("# Lava probe on " + file + "\n");
        Set<Integer> seen = new HashSet<>();
        for (AirflowBackgroundLog.Entry e : dump.entries()) {
            if (!(e instanceof AirflowBackgroundLog.Region b) || !seen.add(b.id())
                    || !only.isEmpty() && !only.contains(b.id())) {
                continue;
            }
            Cell[] palette = new Cell[b.palette().length];
            for (int i = 0; i < palette.length; i++) {
                palette[i] = AirflowReplayTest.cell(b.palette()[i], "code" + i);
            }
            AirflowRegionModel.Spec spec = AirflowReplayTest.spec(b, palette, AirflowReplayTest.Variant.RECORDED);
            spec = spec.withTable(spec.table().withDynamicStart(true));
            AirflowRegionModel m = AirflowRegionModel.build(spec);
            CellGrid3D g = m.region().grid();
            AirFrame f = m.publish();
            int[] tops = spec.tops();
            int nx = g.nx(), ny = g.ny(), nz = g.nz();
            md.append(String.format(Locale.ROOT, "%n## Region %d at %d %d %d (%d × %d × %d); start weight %.3f%n%n",
                    b.id(), spec.x0(), spec.y0(), spec.z0(), nx, ny, nz, m.startWeight()));
            md.append("| Fixed cell (world) | T | Fluid beside it: side, tied?, column top, estimate over background (°C) "
                    + "|\n|---|---|---|\n");
            int fixed = 0, facing = 0, tiedFaces = 0, enclosedFaces = 0;
            int sx = 0, sy = 0, sz = 0;
            for (int y = 0; y < ny; y++) {
                for (int z = 0; z < nz; z++) {
                    for (int x = 0; x < nx; x++) {
                        double t = g.fixedTemperature(g.index(x, y, z));
                        if (Double.isNaN(t)) {
                            continue;
                        }
                        fixed++;
                        sx += x;
                        sy += y;
                        sz += z;
                        StringBuilder beside = new StringBuilder();
                        for (int d = 0; d < 6; d++) {
                            int ax = x + FACES[d][0], ay = y + FACES[d][1], az = z + FACES[d][2];
                            if (!g.inBounds(ax, ay, az) || !g.type(ax, ay, az).isFluid()) {
                                continue;
                            }
                            int top = tops == null ? Integer.MIN_VALUE : tops[az * nx + ax];
                            boolean tied = tops != null && ay >= top;
                            if (tied) {
                                tiedFaces++;
                            } else {
                                enclosedFaces++;
                            }
                            double over = f.temperature(ax + 0.5, ay + 0.5, az + 0.5) - f.background().at(ax, ay, az);
                            beside.append(String.format(Locale.ROOT, "%s %s top %d %+.1f; ", FACE_NAMES[d],
                                    tied ? "TIED" : "enclosed", top, over));
                        }
                        if (beside.length() > 0) {
                            facing++;
                        }
                        md.append(String.format(Locale.ROOT, "| %d %d %d | %.0f | %s |%n", spec.x0() + x,
                                spec.y0() + y, spec.z0() + z, t, beside.length() == 0 ? "none (buried)" : beside));
                    }
                }
            }
            md.append(String.format(Locale.ROOT,
                    "%nFixed cells %d; facing fluid %d; fluid faces tied %d, enclosed %d.%n",
                    fixed, facing, tiedFaces, enclosedFaces));
            if (fixed == 0) {
                continue;
            }
            // The room: enclosed fluid reached from the fixed cells' faces through enclosed fluid, up to tied air.
            boolean[] room = new boolean[nx * ny * nz];
            ArrayDeque<int[]> queue = new ArrayDeque<>();
            for (int y = 0; y < ny; y++) {
                for (int z = 0; z < nz; z++) {
                    for (int x = 0; x < nx; x++) {
                        if (Double.isNaN(g.fixedTemperature(g.index(x, y, z)))) {
                            continue;
                        }
                        for (int[] d : FACES) {
                            queue.add(new int[] {x + d[0], y + d[1], z + d[2]});
                        }
                    }
                }
            }
            int roomCells = 0, leaks = 0;
            double sum = 0, lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
            while (!queue.isEmpty()) {
                int[] c = queue.poll();
                int x = c[0], y = c[1], z = c[2];
                if (!g.inBounds(x, y, z) || !g.type(x, y, z).isFluid()
                        || !Double.isNaN(g.fixedTemperature(g.index(x, y, z)))) {
                    continue;
                }
                if (tops != null && y >= tops[z * nx + x]) {
                    leaks++;
                    continue;
                }
                int i = g.index(x, y, z);
                if (room[i]) {
                    continue;
                }
                room[i] = true;
                roomCells++;
                double over = f.temperature(x + 0.5, y + 0.5, z + 0.5) - f.background().at(x, y, z);
                sum += over;
                lo = Math.min(lo, over);
                hi = Math.max(hi, over);
                if (roomCells > 200_000) {
                    break;
                }
                for (int[] d : FACES) {
                    queue.add(new int[] {x + d[0], y + d[1], z + d[2]});
                }
            }
            md.append(String.format(Locale.ROOT, "%nThe room (enclosed air reached from the lava without crossing tied "
                    + "air): %d cells, estimate over background mean %+.1f, min %+.1f, max %+.1f; %d faces onto tied air.%n",
                    roomCells, roomCells == 0 ? 0 : sum / roomCells, lo, hi, leaks));
            int cx = sx / fixed, cy = sy / fixed, cz = sz / fixed;
            int r = 8;
            for (int y = Math.max(0, cy - 1); y <= Math.min(ny - 1, cy + 4); y++) {
                md.append(String.format(Locale.ROOT, "%nSlice y %d (world), x %d…%d across, z %d…%d down:%n```%n",
                        spec.y0() + y, spec.x0() + Math.max(0, cx - r), spec.x0() + Math.min(nx - 1, cx + r),
                        spec.z0() + Math.max(0, cz - r), spec.z0() + Math.min(nz - 1, cz + r)));
                for (int z = Math.max(0, cz - r); z <= Math.min(nz - 1, cz + r); z++) {
                    for (int x = Math.max(0, cx - r); x <= Math.min(nx - 1, cx + r); x++) {
                        char c;
                        if (!Double.isNaN(g.fixedTemperature(g.index(x, y, z)))) {
                            c = 'L';
                        } else if (g.type(x, y, z) == CellType.SOLID) {
                            c = '#';
                        } else if (g.type(x, y, z) == CellType.DOOR) {
                            c = 'd';
                        } else {
                            c = tops != null && y >= tops[z * nx + x] ? 'o' : '.';
                        }
                        md.append(c);
                    }
                    md.append("   ");
                    for (int x = Math.max(0, cx - r); x <= Math.min(nx - 1, cx + r); x++) {
                        char c;
                        if (!Double.isNaN(g.fixedTemperature(g.index(x, y, z)))) {
                            c = 'L';
                        } else if (!g.type(x, y, z).isFluid()) {
                            c = '#';
                        } else {
                            double over = f.temperature(x + 0.5, y + 0.5, z + 0.5) - f.background().at(x, y, z);
                            c = over < -1 ? '-' : over < 5 ? '.' : (char) ('0' + (int) Math.min(9, over / 10));
                        }
                        md.append(c);
                    }
                    md.append('\n');
                }
                md.append("```\n");
            }
            md.append("\nRight-hand maps: the estimate over background in tens of °C ('.' under 5, '0' 5-10, '1' 10-20, "
                    + "... '9' 90+).\n");
            if (tops != null) {
                md.append(String.format(Locale.ROOT, "%nColumn open heights (world y), same window:%n```%n"));
                for (int z = Math.max(0, cz - r); z <= Math.min(nz - 1, cz + r); z++) {
                    StringBuilder row = new StringBuilder();
                    for (int x = Math.max(0, cx - r); x <= Math.min(nx - 1, cx + r); x++) {
                        row.append(String.format(Locale.ROOT, "%4d", spec.y0() + tops[z * nx + x]));
                    }
                    md.append(row).append('\n');
                }
                md.append("```\n");
            }
        }
        Path out = Path.of("build/reports/airflow-replay/lava-probe.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, md);
        System.out.println(md);
    }
}
