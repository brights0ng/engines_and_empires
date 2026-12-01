// Written by Claude (M8e4, decision 63: which recorded merges the fresh-merge rule builds fresh, and what that does).
package dev.brights0ng.meteodyne.airflow;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import dev.brights0ng.greedyfluids.region.AirFrame;
import dev.brights0ng.meteodyne.airflow.AirflowCells.Cell;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Report-only (M8e4, decision 63): the merged regions of a recording ({@code -Pmeteodyne.airflowReplay}), the regions
 * that ran their tiles just before, and whether {@link AirflowRegionModel#freshMerge} builds each merge fresh: every
 * member opened without a save (or was a fresh merge itself) and the earliest within a minute. A member built from a
 * save counts as not fresh (the dump keeps no save ticks). For each merge, the enclosed air (below its column's open
 * height) over its background at the first frame, as its members opened, each with its own dynamic start behind its
 * borders, against the merged region's own dynamic start; the members and the merge as first built (RECORDED, without
 * saves). Writes {@code build/reports/airflow-replay/fresh-merges.md}.
 */
@EnabledIfSystemProperty(named = "meteodyne.airflowReplay", matches = ".+")
class AirflowFreshMergeReplayTest {

    /** A build in the dump: its entry and when it last opened fresh (game ticks; -1: not fresh, as far as told). */
    private record Build(AirflowBackgroundLog.Region entry, long freshSince) {
    }

    /** A tile, by its index on the grid of 64 × 32 × 64 tiles (the game's, unshifted). */
    private record Tile(int i, int j, int k) {
    }

    @Test
    void freshMerges() throws IOException {
        Path file = Path.of(System.getProperty("meteodyne.airflowReplay"));
        AirflowBackgroundLog.Dump dump = AirflowBackgroundLog.read(file);
        StringBuilder md = new StringBuilder("# Fresh merges on " + file + "\n\n"
                + "| Merge | At (s) | Tiles | Members: id, opened s before, fresh? | Built fresh now? "
                + "| Members as opened: enclosed mean / hottest (°C) "
                + "| Merged estimate: enclosed mean / hottest (°C) |\n"
                + "|---|---|---|---|---|---|---|\n");
        Map<Tile, Build> byTile = new HashMap<>();
        Map<Integer, Build> byId = new HashMap<>();
        int merges = 0, fresh = 0;
        for (AirflowBackgroundLog.Entry e : dump.entries()) {
            if (!(e instanceof AirflowBackgroundLog.Region b) || byId.containsKey(b.id())) {
                continue;
            }
            Tile[] keys = tiles(b);
            long since = b.snapshot() || b.restored() ? -1 : b.tick();
            if (keys.length > 1 && !b.snapshot()) {
                Map<Integer, Build> members = new LinkedHashMap<>();
                boolean whole = true;
                for (Tile k : keys) {
                    Build m = byTile.get(k);
                    if (m == null || !inside(m.entry(), b)) {
                        whole = false;
                        break;
                    }
                    members.put(m.entry().id(), m);
                }
                if (whole) {
                    merges++;
                    long[] sinces = members.values().stream().mapToLong(Build::freshSince).toArray();
                    long at = AirflowRegionModel.freshMerge(sinces, b.tick());
                    since = at;
                    fresh += at >= 0 ? 1 : 0;
                    StringBuilder who = new StringBuilder();
                    double[] as = {0, 0, Double.NEGATIVE_INFINITY};
                    for (Build m : members.values()) {
                        who.append(String.format(Locale.ROOT, "%d, %.0f s, %s; ", m.entry().id(),
                                (b.tick() - m.entry().tick()) / 20.0, m.freshSince() >= 0 ? "fresh" : "from a save"));
                        add(as, estimate(m.entry()));
                    }
                    double[] merged = estimate(b);
                    md.append(String.format(Locale.ROOT,
                            "| %d | %.0f | %d | %s | %s | %+.1f / %+.1f | %+.1f / %+.1f |%n",
                            b.id(), (b.tick() - dump.startTick()) / 20.0, keys.length, who, at >= 0 ? "**yes**" : "no",
                            as[0] / as[1], as[2], merged[0] / merged[1], merged[2]));
                    assertTrue(Double.isFinite(merged[0]), "merge " + b.id());
                }
            }
            Build built = new Build(b, since);
            byId.put(b.id(), built);
            for (Tile k : keys) {
                byTile.put(k, built);
            }
        }
        md.append(String.format(Locale.ROOT, "%n%d merges from running tiles; %d built fresh under decision 63.%n",
                merges, fresh));
        Path out = Path.of("build/reports/airflow-replay/fresh-merges.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, md);
        System.out.println(md);
    }

    private static Tile[] tiles(AirflowBackgroundLog.Region b) {
        int tx = b.nx() / 64, ty = b.ny() / 32, tz = b.nz() / 64;
        Tile[] out = new Tile[tx * ty * tz];
        int n = 0;
        for (int j = 0; j < ty; j++) {
            for (int k = 0; k < tz; k++) {
                for (int i = 0; i < tx; i++) {
                    out[n++] = new Tile(Math.floorDiv(b.x0(), 64) + i, Math.floorDiv(b.y0(), 32) + j,
                            Math.floorDiv(b.z0(), 64) + k);
                }
            }
        }
        return out;
    }

    private static boolean inside(AirflowBackgroundLog.Region m, AirflowBackgroundLog.Region box) {
        return m.x0() >= box.x0() && m.y0() >= box.y0() && m.z0() >= box.z0() && m.x0() + m.nx() <= box.x0() + box.nx()
                && m.y0() + m.ny() <= box.y0() + box.ny() && m.z0() + m.nz() <= box.z0() + box.nz();
    }

    /**
     * A recorded build as first built with the dynamic start on: its enclosed air's offset over its background, summed,
     * the count of those cells, and the hottest.
     */
    private static double[] estimate(AirflowBackgroundLog.Region b) {
        Cell[] palette = new Cell[b.palette().length];
        for (int i = 0; i < palette.length; i++) {
            palette[i] = AirflowReplayTest.cell(b.palette()[i], "code" + i);
        }
        AirflowRegionModel.Spec spec = AirflowReplayTest.spec(b, palette, AirflowReplayTest.Variant.RECORDED);
        spec = spec.withTable(spec.table().withDynamicStart(true));
        AirFrame f = AirflowRegionModel.build(spec).publish();
        int[] tops = spec.tops();
        double sum = 0, max = Double.NEGATIVE_INFINITY;
        int n = 0;
        for (int y = 0; y < f.ny(); y++) {
            for (int z = 0; z < f.nz(); z++) {
                for (int x = 0; x < f.nx(); x++) {
                    if (f.isAir(x + 0.5, y + 0.5, z + 0.5) && (tops == null || y < tops[z * f.nx() + x])) {
                        double d = f.temperature(x + 0.5, y + 0.5, z + 0.5) - f.background().at(x, y, z);
                        sum += d;
                        max = Math.max(max, d);
                        n++;
                    }
                }
            }
        }
        return new double[] {sum, n, max};
    }

    private static void add(double[] into, double[] part) {
        into[0] += part[0];
        into[1] += part[1];
        into[2] = Math.max(into[2], part[2]);
    }
}
