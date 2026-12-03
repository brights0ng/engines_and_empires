// Written by Claude (GreedyFluids M9a).
package dev.brights0ng.meteodyne.airflow;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.IntUnaryOperator;

/**
 * GreedyFluids M9a d2: how many partial blocks sit where air meets a solid, and what the shape rule made them. Over a
 * box of cells, for each cell whose block the scanner calls PARTIAL ({@code ScanFormat.classify}), whether it has both
 * an AIR and a SOLID face neighbour (6-neighbour, by {@link AirflowCells}' codes; doors and cells outside the box are
 * neither), and what {@link AirflowShapeRule} (or a tag before it) made it; tallied by block id and by result.
 *
 * <p>Pure Java: the caller describes each palette entry ({@link Entry}), so the unit test needs no game. The game
 * tests build the entries from block states ({@code ShipSceneGameTests}).
 */
public final class AirflowPartialCount {

    /** What a cell is to a neighbour: AIR or SOLID by {@link AirflowCells}' codes, OTHER for doors and the rest. */
    public enum Face { AIR, SOLID, OTHER }

    /**
     * One palette entry.
     *
     * @param block   the block id
     * @param partial whether the scanner calls it PARTIAL
     * @param face    what {@link AirflowCells} makes it, as a neighbour
     * @param result  what the rule made a partial block (for example {@code "SOLID (shape)"}); unused otherwise
     * @param other   a second classification to compare with (the cross-check's category), or null
     */
    public record Entry(String block, boolean partial, Face face, String result, String other) {
    }

    /** One block id's partial cells: how many, how many at an air/solid face, and by result. */
    public static final class BlockTally {
        private long cells, atBoth;
        private final Map<String, long[]> results = new TreeMap<>();
        private final TreeSet<String> others = new TreeSet<>();

        public long cells() {
            return cells;
        }

        public long atBoth() {
            return atBoth;
        }

        /** Result to {cells, at an air/solid face}. */
        public Map<String, long[]> results() {
            return results;
        }

        /** The cross-check's categories seen for this block. */
        public TreeSet<String> others() {
            return others;
        }

        void add(String result, String other, boolean both, long n) {
            cells += n;
            atBoth += both ? n : 0;
            long[] r = results.computeIfAbsent(result, k -> new long[2]);
            r[0] += n;
            r[1] += both ? n : 0;
            if (other != null) {
                others.add(other);
            }
        }

        void addAll(BlockTally t) {
            cells += t.cells;
            atBoth += t.atBoth;
            t.results.forEach((k, v) -> {
                long[] r = results.computeIfAbsent(k, x -> new long[2]);
                r[0] += v[0];
                r[1] += v[1];
            });
            others.addAll(t.others);
        }
    }

    /** The counts over one or more boxes. */
    public static final class Tally {
        private long cells, partials, atBoth;
        private final Map<String, BlockTally> byBlock = new TreeMap<>();
        private final Map<String, long[]> byResult = new TreeMap<>();

        public long cells() {
            return cells;
        }

        public long partials() {
            return partials;
        }

        public long atBoth() {
            return atBoth;
        }

        public Map<String, BlockTally> byBlock() {
            return byBlock;
        }

        /** Result to {cells, at an air/solid face}. */
        public Map<String, long[]> byResult() {
            return byResult;
        }

        /** Adds another tally to this one. */
        public void addAll(Tally t) {
            cells += t.cells;
            partials += t.partials;
            atBoth += t.atBoth;
            t.byBlock.forEach((k, v) -> byBlock.computeIfAbsent(k, x -> new BlockTally()).addAll(v));
            t.byResult.forEach((k, v) -> {
                long[] r = byResult.computeIfAbsent(k, x -> new long[2]);
                r[0] += v[0];
                r[1] += v[1];
            });
        }

        /** Blocks by cells at an air/solid face, then by partial cells, then by id. */
        public List<Map.Entry<String, BlockTally>> top() {
            List<Map.Entry<String, BlockTally>> out = new ArrayList<>(byBlock.entrySet());
            out.sort(Comparator.<Map.Entry<String, BlockTally>>comparingLong(e -> -e.getValue().atBoth())
                    .thenComparingLong(e -> -e.getValue().cells()).thenComparing(Map.Entry::getKey));
            return out;
        }

        /** A plain-text report: totals, the top {@code limit} blocks and the results. */
        public List<String> report(String title, int limit) {
            List<String> out = new ArrayList<>();
            out.add("== " + title);
            out.add(String.format(Locale.ROOT, "cells %d, partial %d, partial at an air and a solid face %d (%s)",
                    cells, partials, atBoth, share(atBoth, partials)));
            out.add("block | partial | at air+solid | results (cells / at air+solid) | cross-check");
            int n = 0;
            for (Map.Entry<String, BlockTally> e : top()) {
                if (n++ >= limit) {
                    out.add("(" + (byBlock.size() - limit) + " more blocks)");
                    break;
                }
                BlockTally t = e.getValue();
                List<String> rs = new ArrayList<>();
                t.results().forEach((k, v) -> rs.add(k + " " + v[0] + "/" + v[1]));
                out.add(e.getKey() + " | " + t.cells() + " | " + t.atBoth() + " | " + String.join(", ", rs) + " | "
                        + String.join(", ", t.others()));
            }
            out.add("by result:");
            byResult.forEach((k, v) -> out.add("  " + k + ": " + v[0] + " (" + v[1] + " at air+solid)"));
            return out;
        }
    }

    /**
     * Counts over a box {@code nx × ny × nz}; {@code cellAt} gives the palette index of cell {@code (y·nz + z)·nx + x}.
     */
    public static Tally count(int nx, int ny, int nz, IntUnaryOperator cellAt, List<Entry> palette) {
        Tally t = new Tally();
        long[][] perEntry = new long[palette.size()][2]; // {cells, at both}
        for (int y = 0; y < ny; y++) {
            for (int z = 0; z < nz; z++) {
                for (int x = 0; x < nx; x++) {
                    t.cells++;
                    int id = cellAt.applyAsInt((y * nz + z) * nx + x);
                    Entry e = palette.get(id);
                    if (!e.partial()) {
                        continue;
                    }
                    boolean air = false, solid = false;
                    for (int d = 0; d < 6; d++) {
                        int ax = x + DX[d], ay = y + DY[d], az = z + DZ[d];
                        if (ax < 0 || ay < 0 || az < 0 || ax >= nx || ay >= ny || az >= nz) {
                            continue;
                        }
                        Face f = palette.get(cellAt.applyAsInt((ay * nz + az) * nx + ax)).face();
                        air |= f == Face.AIR;
                        solid |= f == Face.SOLID;
                    }
                    perEntry[id][0]++;
                    perEntry[id][1] += air && solid ? 1 : 0;
                }
            }
        }
        for (int i = 0; i < palette.size(); i++) {
            long n = perEntry[i][0];
            if (n == 0) {
                continue;
            }
            Entry e = palette.get(i);
            long both = perEntry[i][1];
            t.partials += n;
            t.atBoth += both;
            BlockTally b = t.byBlock.computeIfAbsent(e.block(), k -> new BlockTally());
            if (both > 0) {
                b.add(e.result(), e.other(), true, both);
            }
            if (n > both) {
                b.add(e.result(), e.other(), false, n - both);
            }
            long[] r = t.byResult.computeIfAbsent(e.result(), k -> new long[2]);
            r[0] += n;
            r[1] += both;
        }
        return t;
    }

    private static String share(long part, long whole) {
        return whole == 0 ? "-" : String.format(Locale.ROOT, "%.1f%%", 100.0 * part / whole);
    }

    private static final int[] DX = {1, -1, 0, 0, 0, 0}, DY = {0, 0, 1, -1, 0, 0}, DZ = {0, 0, 0, 0, 1, -1};

    private AirflowPartialCount() {
    }
}
