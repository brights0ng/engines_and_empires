// Written by Claude (GreedyFluids M8f f2: the air thread's budget shared by player; decisions 67, 71, 72, 73).
package dev.brights0ng.meteodyne.airflow;

/**
 * How the air thread's budget is shared when its regions want more than it (M8f f2), pure Java. Each player (or
 * stand-in) is an owner with a demand: what their regions would cost unthrottled, ns of air-thread time per second.
 * <ul>
 *   <li>Within the budget, every owner gets their demand.</li>
 *   <li>Over it, every owner is sure of an equal slice, budget / owners, or their demand if that is less (decision
 *       67); the rest of the budget goes to the owners over their slice as the same fraction of each one's demand
 *       (decision 73), never less than their slice.</li>
 * </ul>
 * Regions no player keeps (in their grace) take what the owners leave, shared the same way among them.
 */
final class AirflowShares {

    private AirflowShares() {
    }

    /** Bisection steps for the shared fraction (2^-60: exact for any budget that matters). */
    private static final int BISECTIONS = 60;

    /**
     * Each owner's allotment, ns per second, for {@code demand} (ns per second, each ≥ 0) within {@code budget} (ns
     * per second; infinite: no limit). The allotments never exceed the demands, and over the budget they sum to it.
     */
    static double[] allot(double[] demand, double budget) {
        int n = demand.length;
        double total = 0;
        for (double d : demand) {
            total += d;
        }
        if (n == 0 || total <= budget) {
            return demand.clone();
        }
        double slice = budget / n;
        double lo = 0, hi = 1;
        for (int i = 0; i < BISECTIONS; i++) {
            double f = (lo + hi) / 2;
            if (sumFraction(demand, slice, f) > budget) {
                hi = f;
            } else {
                lo = f;
            }
        }
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            out[i] = share(demand[i], slice, lo);
        }
        return out;
    }

    /** An owner's allotment at shared fraction {@code f}: their slice (or demand if less), or f of their demand. */
    private static double share(double d, double slice, double f) {
        return Math.min(d, Math.max(Math.min(d, slice), f * d));
    }

    private static double sumFraction(double[] demand, double slice, double f) {
        double s = 0;
        for (double d : demand) {
            s += share(d, slice, f);
        }
        return s;
    }
}
