// Written by Claude (GreedyFluids M8f f2: the air thread's budget shared by player; decisions 67, 71, 72).
package dev.brights0ng.meteodyne.airflow;

import java.util.Arrays;

/**
 * How the air thread's budget is shared when its regions want more than it (M8f f2), pure Java. Each player (or
 * stand-in) is an owner with a demand: what their regions would cost unthrottled, ns of air-thread time per second.
 * <ul>
 *   <li>Within the budget, every owner gets their demand.</li>
 *   <li>Over it, every owner is sure of an equal slice, budget / owners, or their demand if that is less (decision
 *       67); the rest of the budget goes to the owners over their slice by the {@link Rule}.</li>
 * </ul>
 * Regions no player keeps (in their grace) take what the owners leave, shared the same way among them.
 */
final class AirflowShares {

    /** How the budget left after the slices goes to the owners over theirs. */
    enum Rule {
        /** Each owner over their slice gets the same fraction of their demand (no less than their slice). */
        SAME_FRACTION,
        /** Each owner over their slice gets the same time (max-min fair: a level no owner goes beyond). */
        EVEN_TIME,
        /** The owner with the smaller demand is served in full first. */
        CHEAPER_FIRST
    }

    private AirflowShares() {
    }

    /** Bisection steps for the shared fraction or level (2^-60 of the range: exact for any budget that matters). */
    private static final int BISECTIONS = 60;

    /**
     * Each owner's allotment, ns per second, for {@code demand} (ns per second, each ≥ 0) within {@code budget} (ns
     * per second; infinite: no limit). The allotments never exceed the demands, and over the budget they sum to it.
     */
    static double[] allot(double[] demand, double budget, Rule rule) {
        int n = demand.length;
        double total = 0;
        for (double d : demand) {
            total += d;
        }
        if (n == 0 || total <= budget) {
            return demand.clone();
        }
        double slice = budget / n;
        double[] out = new double[n];
        switch (rule) {
            case SAME_FRACTION -> {
                double lo = 0, hi = 1;
                for (int i = 0; i < BISECTIONS; i++) {
                    double f = (lo + hi) / 2;
                    if (sumFraction(demand, slice, f) > budget) {
                        hi = f;
                    } else {
                        lo = f;
                    }
                }
                for (int i = 0; i < n; i++) {
                    out[i] = Math.min(demand[i], Math.max(Math.min(demand[i], slice), lo * demand[i]));
                }
            }
            case EVEN_TIME -> {
                double lo = slice, hi = Arrays.stream(demand).max().orElse(slice);
                for (int i = 0; i < BISECTIONS; i++) {
                    double level = (lo + hi) / 2;
                    if (sumLevel(demand, level) > budget) {
                        hi = level;
                    } else {
                        lo = level;
                    }
                }
                for (int i = 0; i < n; i++) {
                    out[i] = Math.min(demand[i], lo);
                }
            }
            case CHEAPER_FIRST -> {
                double left = budget;
                for (int i = 0; i < n; i++) {
                    out[i] = Math.min(demand[i], slice);
                    left -= out[i];
                }
                Integer[] order = new Integer[n];
                for (int i = 0; i < n; i++) {
                    order[i] = i;
                }
                Arrays.sort(order, (a, b) -> Double.compare(demand[a], demand[b]));
                for (int i : order) {
                    double extra = Math.min(demand[i] - out[i], Math.max(0, left));
                    out[i] += extra;
                    left -= extra;
                }
            }
        }
        return out;
    }

    private static double sumFraction(double[] demand, double slice, double f) {
        double s = 0;
        for (double d : demand) {
            s += Math.min(d, Math.max(Math.min(d, slice), f * d));
        }
        return s;
    }

    private static double sumLevel(double[] demand, double level) {
        double s = 0;
        for (double d : demand) {
            s += Math.min(d, level);
        }
        return s;
    }
}
