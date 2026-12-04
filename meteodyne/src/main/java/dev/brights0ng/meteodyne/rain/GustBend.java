package dev.brights0ng.meteodyne.rain;

/**
 * How gusts bend each rain streak, and how much denser or thinner they make the rain there (2026-12-04,
 * {@code claude/rain-gust-field-design.md}). On top of the shared lean ({@link RainSlant}, the mean wind, slow), which
 * stays as it was.
 *
 * <ul>
 *   <li><b>Per streak:</b> each streak leans by the gust where it falls ({@code GustField}, shared with the server), so a
 *       gust patch bends the rain it passes and nothing else.</li>
 *   <li><b>Bends travel down:</b> rain at a height takes the gust from when it passed {@link #HEIGHT} blocks above the
 *       ground, as the shared lean does, so a gust enters at the top and runs down the streak.</li>
 *   <li><b>Pinned at the ground:</b> the bend is measured from where the streak lands, so landing spots and splashes
 *       stay put and the camera moving moves nothing; the rain above swings.</li>
 *   <li><b>Storm outflow</b> (the synced surface wind less the mean) adds the same lean everywhere, without the shared
 *       lean's 15 s smoothing (Bright, 2026-12-04).</li>
 *   <li><b>Sheets:</b> where the gust blows harder the rain is drawn denser and greyer, thinner in the lulls
 *       ({@link #density}, {@link #opacity}); what reaches the ground is unchanged.</li>
 * </ul>
 * The gusts are worked out once a tick on a grid every {@link #CELL} blocks around the camera and blended between.
 * Pure Java, tested.
 */
public final class GustBend {

    /** Blocks between bend nodes, up from the ground, and how many. */
    public static final int STEP = 4;
    public static final int NODES = 13;
    /** Where rain is taken to come into the gusts: this far above where it lands. */
    public static final double HEIGHT = STEP * (NODES - 1);
    /** Blocks between grid points. */
    static final int CELL = 4;
    /** The most a gust leans a streak by itself (blocks per block): rain, snow. */
    static final double MAX_RAIN = 0.8;
    static final double MAX_SNOW = 1.2;
    /** How much a one-deviation gust adds to how many streaks are drawn, and to their opacity. */
    static final double SHEET_DENSITY = 0.3;
    static final double SHEET_OPACITY = 0.2;

    /** The gust at (x, z) at time {@code seconds}: {x, z} m/s and along-wind deviations. */
    @FunctionalInterface
    public interface Field {
        void at(double x, double z, double seconds, double[] out);
    }

    private int n;
    private int originX;
    private int originZ;
    private float[] rainX = new float[0];
    private float[] rainZ = new float[0];
    private float[] snowX = new float[0];
    private float[] snowZ = new float[0];
    private float[] sheet = new float[0];
    private boolean hasRain;
    private boolean hasSnow;
    private final double[] tmp = new double[3];
    private final double[] lean = new double[2 * NODES];

    /**
     * Works out the gusts around (camX, camZ) out to {@code radius} blocks at time {@code seconds}: for rain if
     * {@code rain}, for snow if {@code snow} (the other is left out, as it isn't drawn).
     */
    public void update(Field field, double camX, double camZ, int radius, double seconds, boolean rain, boolean snow) {
        n = 2 * (radius / CELL + 2) + 1;
        originX = Math.floorDiv((int) Math.floor(camX), CELL) * CELL - (n / 2) * CELL;
        originZ = Math.floorDiv((int) Math.floor(camZ), CELL) * CELL - (n / 2) * CELL;
        int size = n * n * NODES;
        if (rainX.length != size) {
            rainX = new float[size];
            rainZ = new float[size];
            snowX = new float[size];
            snowZ = new float[size];
            sheet = new float[n * n];
        }
        hasRain = rain;
        hasSnow = snow;
        double rainFall = Precip.RAIN.fallMps(RainSlant.REF_STRENGTH);
        double snowFall = Precip.SNOW.fallMps(0);
        for (int k = 0; k < n; k++) {
            for (int i = 0; i < n; i++) {
                int cell = k * n + i;
                double x = originX + i * CELL;
                double z = originZ + k * CELL;
                for (int j = 0; j < NODES; j++) {
                    double above = HEIGHT - j * STEP;
                    if (rain) {
                        field.at(x, z, seconds - above / rainFall, tmp);
                        rainX[cell * NODES + j] = (float) tmp[0];
                        rainZ[cell * NODES + j] = (float) tmp[1];
                        if (j == NODES - 1) {
                            sheet[cell] = (float) tmp[2];
                        }
                    }
                    if (snow) {
                        field.at(x, z, seconds - above / snowFall, tmp);
                        snowX[cell * NODES + j] = (float) tmp[0];
                        snowZ[cell * NODES + j] = (float) tmp[1];
                        if (j == NODES - 1 && !rain) {
                            sheet[cell] = (float) tmp[2];
                        }
                    }
                }
            }
        }
    }

    /** The gust at node {@code j} over (x, z), blended from the grid, into {@code out} {x, z}; none off the grid. */
    private void sample(boolean snow, double x, double z, int j, double[] out) {
        if (n == 0 || (snow ? !hasSnow : !hasRain)) {
            out[0] = out[1] = 0;
            return;
        }
        float[] gx = snow ? snowX : rainX;
        float[] gz = snow ? snowZ : rainZ;
        double fx = (x - originX) / CELL;
        double fz = (z - originZ) / CELL;
        int i0 = (int) Math.floor(fx);
        int k0 = (int) Math.floor(fz);
        if (i0 < 0 || k0 < 0 || i0 + 1 >= n || k0 + 1 >= n) {
            out[0] = out[1] = 0;
            return;
        }
        double tx = fx - i0, tz = fz - k0;
        int c00 = (k0 * n + i0) * NODES + j, c10 = c00 + NODES, c01 = c00 + n * NODES, c11 = c01 + NODES;
        out[0] = (gx[c00] * (1 - tx) + gx[c10] * tx) * (1 - tz) + (gx[c01] * (1 - tx) + gx[c11] * tx) * tz;
        out[1] = (gz[c00] * (1 - tx) + gz[c10] * tx) * (1 - tz) + (gz[c01] * (1 - tx) + gz[c11] * tx) * tz;
    }

    /** The along-wind gust over (x, z) now, in deviations (0 off the grid). */
    public double deviation(double x, double z) {
        if (n == 0) {
            return 0;
        }
        double fx = (x - originX) / CELL;
        double fz = (z - originZ) / CELL;
        int i0 = (int) Math.floor(fx);
        int k0 = (int) Math.floor(fz);
        if (i0 < 0 || k0 < 0 || i0 + 1 >= n || k0 + 1 >= n) {
            return 0;
        }
        double tx = fx - i0, tz = fz - k0;
        int c = k0 * n + i0;
        return (sheet[c] * (1 - tx) + sheet[c + 1] * tx) * (1 - tz)
                + (sheet[c + n] * (1 - tx) + sheet[c + n + 1] * tx) * tz;
    }

    /** How many more streaks to draw where the gust is {@code deviation} (1 = as many as without gusts). */
    public static double density(double deviation) {
        return Math.max(0.4, Math.min(1.75, 1 + SHEET_DENSITY * deviation));
    }

    /** How much more opaque the streaks are there. */
    public static double opacity(double deviation) {
        return Math.max(0.6, Math.min(1.4, 1 + SHEET_OPACITY * deviation));
    }

    /**
     * Works out the bend of {@code c} (falling at {@code fallMps}, its gust taken over (x, z): where it passes eye
     * level, which is always on the grid) into its {@link Bend}, keeping last tick's for interpolation.
     * {@code frontX, frontZ}: storm outflow, m/s.
     */
    public void bend(RainColumn c, Precip kind, double fallMps, double x, double z, double frontX, double frontZ) {
        Bend b = c.bend;
        if (b == null) {
            b = new Bend();
            c.bend = b;
        } else {
            b.keep();
        }
        boolean snow = kind == Precip.SNOW;
        double max = snow ? MAX_SNOW : MAX_RAIN;
        double v = Math.max(0.1, fallMps);
        for (int j = 0; j < NODES; j++) {
            sample(snow, x, z, j, tmp);
            double lx = (tmp[0] + frontX) / v;
            double lz = (tmp[1] + frontZ) / v;
            double len = Math.hypot(lx, lz);
            if (len > max) {
                lx *= max / len;
                lz *= max / len;
            }
            lean[2 * j] = lx;
            lean[2 * j + 1] = lz;
        }
        b.x[0] = 0;
        b.z[0] = 0;
        for (int j = 1; j < NODES; j++) {
            // Further up is further upwind.
            b.x[j] = (float) (b.x[j - 1] - STEP * (lean[2 * j - 2] + lean[2 * j]) / 2);
            b.z[j] = (float) (b.z[j - 1] - STEP * (lean[2 * j - 1] + lean[2 * j + 1]) / 2);
        }
        b.topX = (float) lean[2 * NODES - 2];
        b.topZ = (float) lean[2 * NODES - 1];
        b.base = c.ground;
        if (!b.started) {
            b.keep();
            b.started = true;
        }
    }

    /** One streak's bend: sideways offsets at nodes {@link #STEP} blocks apart up from where it lands. */
    public static final class Bend {
        final float[] x = new float[NODES];
        final float[] z = new float[NODES];
        final float[] prevX = new float[NODES];
        final float[] prevZ = new float[NODES];
        float topX, topZ, prevTopX, prevTopZ;
        double base;
        boolean started;

        void keep() {
            System.arraycopy(x, 0, prevX, 0, NODES);
            System.arraycopy(z, 0, prevZ, 0, NODES);
            prevTopX = topX;
            prevTopZ = topZ;
        }

        /** The bend at world height {@code y}, partial tick {@code pt}, x then z into {@code out}. */
        public void at(double y, float pt, double[] out) {
            double t = (y - base) / STEP;
            if (t <= 0) {
                out[0] = out[1] = 0;
                return;
            }
            int last = NODES - 1;
            if (t >= last) {
                double above = (t - last) * STEP;
                out[0] = lerp(pt, prevX[last], x[last]) - above * lerp(pt, prevTopX, topX);
                out[1] = lerp(pt, prevZ[last], z[last]) - above * lerp(pt, prevTopZ, topZ);
                return;
            }
            int j = (int) t;
            double f = t - j;
            double x0 = lerp(pt, prevX[j], x[j]), x1 = lerp(pt, prevX[j + 1], x[j + 1]);
            double z0 = lerp(pt, prevZ[j], z[j]), z1 = lerp(pt, prevZ[j + 1], z[j + 1]);
            out[0] = x0 + (x1 - x0) * f;
            out[1] = z0 + (z1 - z0) * f;
        }

        /** The height of bend node {@code j}, world y. */
        public double nodeY(int j) {
            return base + j * STEP;
        }

        private static double lerp(float pt, float a, float b) {
            return a + (b - a) * pt;
        }
    }
}
