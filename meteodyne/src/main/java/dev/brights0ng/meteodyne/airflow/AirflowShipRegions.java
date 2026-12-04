// Written by Claude (M9b). Edited by Claude: the readers' outside air and the region at a plot point; bodies aboard,
// the near and far tiers (M9c). Edited by Claude: saved into its plot chunks and built from them; cleared when its ship
// is removed; a big ship cut into tiles with EXCHANGE between them, grouped once per geometry (M9d). Edited by Claude:
// recorded into the background dump under negative ids (M9e).
package dev.brights0ng.meteodyne.airflow;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import dev.brights0ng.greedyfluids.grid.CellGrid3D.FaceBoundary;
import dev.brights0ng.greedyfluids.grid.CellGrid3D.Side;
import dev.brights0ng.meteodyne.Meteodyne;
import dev.brights0ng.meteodyne.climate.Temperature;
import dev.brights0ng.meteodyne.heat.world.HeatShips;
import dev.brights0ng.meteodyne.heat.world.HeatWorld;
import dev.brights0ng.meteodyne.rain.WeatherConfig;
import dev.brights0ng.meteodyne.ships.Ships;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The air regions of ships (GreedyFluids M9 part b2; Bright's decisions 2–7, 13, 14 and 18), beside the world's tiles
 * ({@link AirflowRegions}, which owns this manager and shares its air thread and section cache).
 * <ul>
 *   <li><b>The ship's box</b>, in its plot grid: the ship's block bounds grown by 1 on every side and rounded out to
 *       whole sections. Gravity runs along plot −y; the ship's tilt is ignored. A box up to
 *       {@link #MAX_X}×{@link #MAX_Y}×{@link #MAX_Z} is one region.</li>
 *   <li><b>Big ships (M9d, decision 6):</b> a bigger box is cut into tiles on the world's tile grid
 *       ({@link AirflowTiles}) in plot blocks. The OUTSIDE set is worked out once over the whole box and sliced per
 *       tile; a tile with no simulated air doesn't run. A cut face is EXCHANGE where simulated air is on both sides
 *       (the far side read from the neighbouring region's latest frame, as the world's borders are) and OPEN where the
 *       cell across is OUTSIDE. Under {@code [heat] airflowMergeTiles} the tiles are grouped into regions of up to
 *       {@link AirflowMerge#MAX_TILES} tiles once per geometry (decision 18: bounds and OUTSIDE set;
 *       {@link AirflowShipCells#group}). A ship's regions live, retire and rebuild together.</li>
 *   <li><b>OUTSIDE:</b> the deck air and everything around the ship ({@link AirflowShipCells}), an open boundary at the
 *       background's pressure, wind and temperature. The background is uniform: no lattice, no tops.</li>
 *   <li><b>Boundary:</b> the background is Meteodyne's temperature at the ship's world centre, the wind the wind
 *       against it in its own frame ({@link HeatShips#shipAir}), its speed capped at {@code [heat] airflowShipWindCap};
 *       sent again every {@link AirflowRegions#WEATHER_TICKS} ticks when either moved a step.</li>
 *   <li><b>Life:</b> a ship's regions run while a player is within {@link #NEAR} blocks of its bounds (the nearest one
 *       owns their slots, so that player's slice pays), and retire {@link AirflowRegions#GRACE_TICKS} after the last
 *       one left; at once when the ship is removed or unloaded.</li>
 *   <li><b>Saves (M9d, decision 4):</b> as a world tile's: every {@link AirflowRegions#SAVE_TICKS}, when a region
 *       retires and when the server stops, written into its plot chunks ({@link AirflowChunkData}, with the chunks); a
 *       region is built from what they hold, decayed toward the background, which is the outside air where the ship is
 *       when it opens. A ship removed for good (disassembled, landed: decision 5) has its plot chunks' saves cleared and
 *       its last saves dropped, so one assembled again starts fresh. A ship unloaded keeps its last periodic save (its
 *       plot chunks are gone before a retirement's save comes back from the air thread).</li>
 *   <li><b>Edits:</b> block edits and sources in a region's box go to it at the end of the tick. One that changes the
 *       bounds or the OUTSIDE set rebuilds all of the ship's regions from their own saves instead: their heat kept,
 *       their air's motion from still, the tiles grouped again.</li>
 *   <li><b>Bodies (M9c):</b> every {@link AirflowRegions#WEATHER_TICKS} ticks, the players and stand-ins aboard (their
 *       body's world point carried into the plot, {@code Ships.plotPoint}; one kept in the plot as it is) heat the
 *       region holding them at {@link AirflowSources#PLAYER_WATTS} each, as in the world's tiles, and are its readers:
 *       the near and far tiers ({@code [heat] airflowNearRadius}, {@code airflowFarGate}) as the world's tiles have
 *       them, every cell far until the first bodies come.</li>
 * </ul>
 */
public final class AirflowShipRegions implements AirflowSections.Listener {

    /** A player this close to a ship's bounds keeps its regions running, blocks (decision 4). */
    public static final double NEAR = 16;
    /** The largest box run as one region, cells; a bigger one is cut into tiles (M9d). */
    public static final int MAX_X = AirflowShipCells.MAX_X, MAX_Y = AirflowShipCells.MAX_Y,
            MAX_Z = AirflowShipCells.MAX_Z;
    /** How often ships are matched to players and their bounds read, ticks. */
    static final int SCAN_TICKS = AirflowRegions.WEATHER_TICKS;
    /** How long a rebuild waits for the old regions' saves before starting from the plot chunks', ticks. */
    static final long SAVE_WAIT_TICKS = 100;
    /** The owner game tests keep a ship's regions with. */
    static final UUID TEST_KEEPER = UUID.nameUUIDFromBytes("meteodyne:airflow-ship-test".getBytes());

    /** One ship: its box, its OUTSIDE set and its regions, which live and retire together (M9d). */
    private static final class Hull {
        final Object ship;
        int[] bounds;
        /** The ship's whole box, {x0, y0, z0, nx, ny, nz}, and its sections (all wanted while the ship runs). */
        int[] w;
        long[] sections;
        long[] oldSections;
        /** The OUTSIDE mask over the whole box as last built; null before. */
        boolean[] mask;
        boolean built;
        boolean near;
        UUID owner;
        long emptySince = -1;
        boolean dirty;
        boolean rebuild;
        long saveAskedAt;
        final Set<AirflowRuntime.Slot> awaitSaves = Collections.newSetFromMap(new IdentityHashMap<>());
        final List<AirflowSaved.Tile> saves = new ArrayList<>();
        int rebuilds;
        /** Which layout its regions were built in: a neighbour's frame is read only from the same one. */
        int gen;
        int tiles, kept;
        final List<Region> regions = new CopyOnWriteArrayList<>();
        long airTick = Long.MIN_VALUE;
        double[] air;

        Hull(Object ship) {
            this.ship = ship;
        }

        boolean holds(long section) {
            for (long s : sections) {
                if (s == section) {
                    return true;
                }
            }
            return false;
        }
    }

    /** One region of a ship: the whole ship's box, or a group of its tiles (M9d). */
    public static final class Region {
        private final int id;
        private final Hull hull;
        private int x0, y0, z0, nx, ny, nz;
        private long[] sections;
        private boolean[] outside;
        private volatile AirflowRuntime.Slot slot;
        private volatile int gen = -1;
        private UUID ownerSent;
        private AirflowRuntime.Slot ownerSlot;
        private long built = -1, retryAt = -1;
        private double sentT = Double.NaN, sentWindX, sentWindZ;
        private double airT = Double.NaN;
        private boolean hadBodies;
        private int bodiesSent;
        private boolean geometryChanged;
        private final Long2ObjectOpenHashMap<AirflowSources.Power> driven = new Long2ObjectOpenHashMap<>();
        private final List<Object> pending = new ArrayList<>();
        private volatile AirflowRegionModel.Spec spec;

        private Region(int id, Hull hull) {
            this.id = id;
            this.hull = hull;
        }

        public int id() {
            return id;
        }

        public Object ship() {
            return hull.ship;
        }

        /** The box: {x0, y0, z0, nx, ny, nz}, plot blocks. */
        public int[] box() {
            return new int[] {x0, y0, z0, nx, ny, nz};
        }

        /** The ship's block bounds its regions were last built or checked with, plot blocks, inclusive. */
        public int[] bounds() {
            return hull.bounds.clone();
        }

        /** The OUTSIDE mask it was built with (region cell index), or null before its first build. */
        public boolean[] outside() {
            return outside;
        }

        public AirflowRuntime.Slot slot() {
            return slot;
        }

        /** The background last sent, C, and the wind, m/s (plot frame). */
        public double sentT() {
            return sentT;
        }

        public double sentWindX() {
            return sentWindX;
        }

        public double sentWindZ() {
            return sentWindZ;
        }

        /**
         * The outside air the readers' offset is taken from, C (M9c): {@code Temperature.at} at the ship's world
         * centre ({@link AirflowShipRegions#airNow}), as last read (at its build, then every
         * {@link AirflowRegions#WEATHER_TICKS} ticks); NaN before its first build.
         */
        public double outsideT() {
            return airT;
        }

        /** Whether a player (or a game test) near its ship keeps it running; else it is in its grace. */
        public boolean near() {
            return hull.near;
        }

        /** How many bodies it was last sent (M9c). */
        public int bodiesSent() {
            return bodiesSent;
        }

        /** The spec it was last built from. */
        AirflowRegionModel.Spec spec() {
            return spec;
        }

        /** Whether it was last built from a save (its plot chunks', or its own for a rebuild; M9d). */
        public boolean restored() {
            return spec != null && spec.saved() != null;
        }

        /** Rebuilds of its ship's regions from an edit to its bounds or OUTSIDE set so far. */
        public int rebuilds() {
            return hull.rebuilds;
        }

        /** Whether a rebuild of its ship's regions is waiting (for their saves or their sections). */
        public boolean rebuilding() {
            return hull.rebuild;
        }

        public boolean contains(int x, int y, int z) {
            return x >= x0 && x < x0 + nx && y >= y0 && y < y0 + ny && z >= z0 && z < z0 + nz;
        }
    }

    private final ServerLevel level;
    private final AirflowRuntime runtime;
    private final AirflowSections sections;
    /** The stand-ins' world positions (the world's manager keeps them). */
    private final Supplier<List<Vec3>> standIns;
    /** The running recording, or null (M9e: its background dump holds the ships' regions under negative ids). */
    private final Supplier<AirflowRecorder> recorder;
    private final List<Hull> hulls = new ArrayList<>();
    private final Map<Object, Hull> byShip = new IdentityHashMap<>();
    /** Every slot made here, until the runtime and its save queue let it go: their saves are not the world's. */
    private final Set<AirflowRuntime.Slot> slots = Collections.newSetFromMap(new WeakHashMap<>());
    /** The slots of ships removed for good: their last save is dropped, not written (M9d). */
    private final Set<AirflowRuntime.Slot> dropped = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Object> keptForTests = Collections.newSetFromMap(new IdentityHashMap<>());
    private AirflowMerge.Mode mergeForTests;
    private int nextId = 1;
    private long opened, retired, rebuilt, removedRetired, graceRetired, cleared;

    AirflowShipRegions(ServerLevel level, AirflowRuntime runtime, AirflowSections sections,
                       Supplier<List<Vec3>> standIns, Supplier<AirflowRecorder> recorder) {
        this.level = level;
        this.runtime = runtime;
        this.sections = sections;
        this.standIns = standIns;
        this.recorder = recorder;
        HeatShips.get().watchRemovals(level, this::removed); // M9d
    }

    /** What becomes of a save the air thread packed (M9d). */
    enum SaveFate { NOT_SHIP, WRITE, DROP }

    /** The section keys of a box, in {@link AirflowRegionModel.Spec#sections} order. */
    static long[] sectionKeys(int[] box) {
        int nsx = box[3] / 16, nsy = box[4] / 16, nsz = box[5] / 16;
        long[] out = new long[nsx * nsy * nsz];
        for (int j = 0; j < nsy; j++) {
            for (int k = 0; k < nsz; k++) {
                for (int i = 0; i < nsx; i++) {
                    out[(j * nsz + k) * nsx + i] = SectionPos.asLong((box[0] >> 4) + i, (box[1] >> 4) + j,
                            (box[2] >> 4) + k);
                }
            }
        }
        return out;
    }

    // ---- the manager ----

    /** The running regions, every ship's. */
    public List<Region> regions() {
        List<Region> out = new ArrayList<>();
        for (Hull h : hulls) {
            out.addAll(h.regions);
        }
        return Collections.unmodifiableList(out);
    }

    /** A region's id in the background dump (M9e): the negative of its own, apart from the world's tiles'. */
    static int dumpId(Region r) {
        return -r.id;
    }

    /**
     * Writes the running regions into a recording just started (M9e), as built, then with the weather sent last, as
     * the world's tiles are.
     */
    void snapshot(AirflowRecorder rec) {
        for (Region r : regions()) {
            AirflowRuntime.Slot slot = r.slot;
            if (r.spec != null && slot != null && slot.status() == AirflowRuntime.Status.RUNNING) {
                rec.regionBuilt(dumpId(r), r.spec, true);
                if (!Double.isNaN(r.sentT)) {
                    rec.weatherSent(dumpId(r), new AirflowRegionModel.Weather(r.sentT, r.sentWindX, r.sentWindZ));
                }
            }
        }
    }

    /** The ship's first region, or null (a ship up to {@link #MAX_X}×{@link #MAX_Y}×{@link #MAX_Z} has one). */
    public Region regionOf(Object ship) {
        Hull h = byShip.get(ship);
        return h == null || h.regions.isEmpty() ? null : h.regions.get(0);
    }

    /** The ship's regions (M9d), in its layout's order; none before they are built. */
    public List<Region> regionsOf(Object ship) {
        Hull h = byShip.get(ship);
        return h == null ? List.of() : List.copyOf(h.regions);
    }

    /**
     * The ship's layout (M9d): {the tiles its box is cut into (1 when it isn't), those with simulated air, its
     * regions}; null before it is built.
     */
    public int[] layoutOf(Object ship) {
        Hull h = byShip.get(ship);
        return h == null || !h.built ? null : new int[] {h.tiles, h.kept, h.regions.size()};
    }

    /**
     * The region whose box holds plot point (x, y, z), or null (M9c). Its slot may not be running yet; a reader
     * checks.
     */
    public Region regionAt(double x, double y, double z) {
        int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
        for (Hull h : hulls) {
            for (Region r : h.regions) {
                if (r.contains(bx, by, bz)) {
                    return r;
                }
            }
        }
        return null;
    }

    /**
     * Regions opened, retired (of them: ships removed or unloaded, graces run out; ships, not regions), rebuilds by
     * edits (ships), and plot chunks whose saves were cleared (M9d) so far.
     */
    public long[] counts() {
        return new long[] {opened, retired, removedRetired, graceRetired, rebuilt, cleared};
    }

    /** Game tests: keeps a ship's regions running as a player beside it would (false: lets them go into their grace). */
    public void keepForTests(Object ship, boolean keep) {
        if (keep) {
            keptForTests.add(ship);
        } else {
            keptForTests.remove(ship);
        }
    }

    /** Game tests: how ships opened from now on group their tiles (null: {@code [heat] airflowMergeTiles}; M9d). */
    public void mergeForTests(AirflowMerge.Mode mode) {
        mergeForTests = mode;
    }

    /**
     * Game tests (M9d): the ship's whole box as one region, uncut, built from what its regions were built from (the
     * same sections, sources and outside air), with no saves: what its tiles are compared against.
     */
    public AirflowRegionModel.Spec wholeSpec(Object ship) {
        Hull h = byShip.get(ship);
        if (h == null || !h.built || h.regions.isEmpty()) {
            throw new IllegalStateException("the ship's regions are not built");
        }
        AirflowRegionModel.Spec s = h.regions.get(0).spec;
        AirflowSections.Codes[] codes = codes(h.sections);
        boolean[] mask = AirflowShipCells.outside(h.w, h.bounds, codes, AirflowCells.table());
        double[][] src = sources(h.w, h.sections, new Long2ObjectOpenHashMap<>());
        if (mask == null || src == null) {
            throw new IllegalStateException("the ship's sections are not cached");
        }
        return new AirflowRegionModel.Spec(h.w[0], h.w[1], h.w[2], h.w[3], h.w[4], h.w[5], codes, s.table(),
                s.backgroundT(), s.windX(), s.windZ(), toInts(src[0]), src[1], src[2], null, s.now(), null, null,
                s.kappa(), s.sourceRadius(), s.nearRadius(), s.farGate(), mask, null);
    }

    /** One server tick (from {@link AirflowRegions#tick}). */
    void tick(long now) {
        if (now % SCAN_TICKS == 0) {
            scan(now);
        }
        for (Hull h : List.copyOf(hulls)) {
            service(h, now);
        }
    }

    /**
     * Retires every region (the manager is stopping; the air thread has packed their saves, which the manager has
     * written).
     */
    void stop() {
        HeatShips.get().watchRemovals(level, null);
        for (Hull h : List.copyOf(hulls)) {
            retire(h);
        }
        keptForTests.clear();
    }

    /**
     * Takes a save the air thread packed (M9d): a ship's is handed to a rebuild waiting for it and written into its
     * plot chunks like a tile's ({@link SaveFate#WRITE}), unless its ship was removed for good ({@link SaveFate#DROP});
     * not a ship's, {@link SaveFate#NOT_SHIP}.
     */
    SaveFate takeSave(AirflowRuntime.Save s) {
        if (!slots.contains(s.slot())) {
            return SaveFate.NOT_SHIP;
        }
        if (dropped.contains(s.slot())) {
            return SaveFate.DROP;
        }
        for (Hull h : hulls) {
            if (h.awaitSaves.remove(s.slot())) {
                h.saves.add(s.tile());
            }
        }
        return SaveFate.WRITE;
    }

    /**
     * A ship removed for good (M9d, decision 5): its regions retired, their last saves dropped, and its plot chunks'
     * saves cleared, so a ship assembled again in that plot starts fresh. Server thread, before Sable removes it.
     */
    private void removed(Object ship) {
        Hull h = byShip.get(ship);
        if (h != null) {
            for (Region r : h.regions) {
                if (r.slot != null) {
                    dropped.add(r.slot);
                }
            }
            retire(h);
            removedRetired++;
        }
        for (net.minecraft.world.level.chunk.LevelChunk chunk : HeatShips.get().plotChunks(ship)) {
            if (chunk.hasData(AirflowContent.CHUNK_DATA)) {
                chunk.removeData(AirflowContent.CHUNK_DATA);
                chunk.setUnsaved(true);
                cleared++;
            }
        }
    }

    /** Matches ships to the players near them, opens and closes their regions, and notes ships whose bounds moved. */
    private void scan(long now) {
        HeatShips ships = HeatShips.get();
        List<Object> all = ships.ships(level);
        Set<Object> present = Collections.newSetFromMap(new IdentityHashMap<>());
        present.addAll(all);
        for (Hull h : List.copyOf(hulls)) {
            if (!present.contains(h.ship)) {
                retire(h); // removed or disassembled: at once, unsaved
                removedRetired++;
            }
        }
        keptForTests.retainAll(present);
        List<ServerPlayer> people = new ArrayList<>();
        for (ServerPlayer p : level.players()) {
            if (!p.isSpectator()) {
                people.add(p);
            }
        }
        for (Object ship : all) {
            AABB wb = ships.worldBounds(ship);
            AABB reach = wb.inflate(NEAR);
            Vec3 centre = wb.getCenter();
            ServerPlayer nearest = null;
            double best = Double.POSITIVE_INFINITY;
            for (ServerPlayer p : people) {
                if (reach.contains(p.position())) {
                    double d = p.position().distanceToSqr(centre);
                    if (d < best) {
                        best = d;
                        nearest = p;
                    }
                }
            }
            boolean kept = keptForTests.contains(ship);
            Hull h = byShip.get(ship);
            if (nearest == null && !kept) {
                if (h != null) {
                    h.near = false;
                    h.owner = null;
                }
                continue;
            }
            if (h == null) {
                h = open(ship);
                if (h == null) {
                    continue;
                }
            }
            h.near = true;
            h.owner = nearest != null ? nearest.getUUID() : TEST_KEEPER;
            int[] b = ships.plotBounds(ship);
            if (!Arrays.equals(b, h.bounds)) {
                h.dirty = true;
            }
        }
    }

    /** Opens a ship (its sections wanted; its regions built once they are cached), or null if it has no blocks. */
    private Hull open(Object ship) {
        int[] b = HeatShips.get().plotBounds(ship);
        if (b == null) {
            return null;
        }
        int[] box = AirflowShipCells.box(b);
        if (!fits(box)) {
            return null;
        }
        Hull h = new Hull(ship);
        h.w = box;
        h.sections = sectionKeys(box);
        h.bounds = b;
        for (long s : h.sections) {
            sections.want(s);
        }
        hulls.add(h);
        byShip.put(ship, h);
        return h;
    }

    /** Whether a box is inside the build height. */
    private boolean fits(int[] box) {
        return box[1] >> 4 >= level.getMinSection() && (box[1] + box[4]) >> 4 <= level.getMaxSection();
    }

    private void retire(Hull h) {
        if (!hulls.remove(h)) {
            return;
        }
        byShip.remove(h.ship, h);
        for (Region r : h.regions) {
            retire(r);
        }
        h.regions.clear();
        for (long s : h.sections) {
            sections.release(s);
        }
        if (h.oldSections != null) {
            for (long s : h.oldSections) {
                sections.release(s);
            }
        }
    }

    private void retire(Region r) {
        if (r.slot != null) {
            runtime.retire(r.slot);
            AirflowRecorder rec = recorder.get();
            if (rec != null) {
                rec.retired(dumpId(r)); // M9e
            }
        }
        retired++;
    }

    private boolean ready(Hull h) {
        for (long s : h.sections) {
            if (!sections.ready(s)) {
                return false;
            }
        }
        return true;
    }

    private void service(Hull h, long now) {
        if (HeatShips.get().gone(h.ship)) {
            // removed or unloaded since the last scan: retired at once, before its air is read anew from a stale ship
            // (a weather step then would leave its retirement's save against the wrong background)
            retire(h);
            removedRetired++;
            return;
        }
        for (Region r : h.regions) {
            if (r.slot != null && (r.ownerSent != h.owner || r.ownerSlot != r.slot)) {
                r.slot.owners(h.owner == null ? new UUID[0] : new UUID[] {h.owner}); // M8f f2: that player's slice
                r.ownerSent = h.owner;
                r.ownerSlot = r.slot;
            }
        }
        if (h.near) {
            h.emptySince = -1;
        } else if (h.emptySince < 0) {
            h.emptySince = now;
        } else if (now - h.emptySince >= AirflowRegions.GRACE_TICKS) {
            retire(h);
            graceRetired++;
            return;
        }
        if (!h.built) {
            if (ready(h)) {
                h.dirty = false;
                layout(h, null, now);
            }
            return;
        }
        if (h.dirty && !h.rebuild) {
            check(h);
            if (!hulls.contains(h)) {
                return;
            }
        }
        if (h.rebuild) {
            advanceRebuild(h, now);
            return;
        }
        for (Region r : h.regions) {
            service(h, r, now);
        }
    }

    private void service(Hull h, Region r, long now) {
        switch (r.slot.status()) {
            case FAILED -> {
                if (r.slot.diverged()) {
                    // its values ran away: built again at once (its saves are dropped)
                    Meteodyne.LOGGER.warn("Airflow: ship region {} ran away ({}); it is built again", r.id,
                            r.slot.failure());
                    replace(h, r, now);
                } else if (r.retryAt < 0) {
                    r.retryAt = now + AirflowRuntime.backoffTicks(r.slot.failures());
                } else if (now >= r.retryAt && ready(h)) {
                    replace(h, r, now);
                }
            }
            case RUNNING -> {
                if ((now - r.built) % AirflowRegions.WEATHER_TICKS == 0) {
                    weather(h, r, now);
                    pollDriven(r);
                    bodies(r);
                }
                if (now > r.built && (now - r.built) % AirflowRegions.SAVE_TICKS == 0) {
                    r.slot.requestSave(); // M9d: as a tile's
                }
            }
            default -> {
            }
        }
    }

    /**
     * After edits or a bounds change: reads the bounds and the OUTSIDE set again. Unchanged, the edits go to the
     * regions; changed, the ship's regions are rebuilt (the edits are in the codes they are rebuilt from).
     */
    private void check(Hull h) {
        h.dirty = false;
        int[] b = HeatShips.get().plotBounds(h.ship);
        if (b == null) {
            retire(h);
            return;
        }
        int[] box = AirflowShipCells.box(b);
        if (!Arrays.equals(box, h.w)) {
            if (!fits(box)) {
                retire(h);
                return;
            }
            long[] old = h.sections;
            h.w = box;
            h.sections = sectionKeys(box);
            for (long s : h.sections) {
                sections.want(s);
            }
            if (h.oldSections == null) {
                h.oldSections = old; // released once the rebuild is running
            } else {
                for (long s : old) {
                    sections.release(s);
                }
            }
            h.bounds = b;
            startRebuild(h);
            return;
        }
        boolean[] mask = AirflowShipCells.outside(h.w, b, codes(h.sections), AirflowCells.table());
        h.bounds = b;
        if (mask == null || !Arrays.equals(mask, h.mask)) {
            startRebuild(h);
            return;
        }
        AirflowRecorder rec = recorder.get();
        for (Region r : h.regions) {
            for (Object e : r.pending) {
                r.slot.post(e);
                if (rec != null) { // M9e
                    if (e instanceof AirflowBatch.Change c) {
                        rec.editSent(dumpId(r), c.x(), c.y(), c.z(), c.after());
                    } else if (e instanceof AirflowRegionModel.SourceChange c) {
                        rec.sourceSent(dumpId(r), c.x(), c.y(), c.z(), c.watts(), c.limit());
                    }
                }
            }
            r.pending.clear();
        }
    }

    private void startRebuild(Hull h) {
        h.rebuild = true;
        h.saves.clear();
        h.awaitSaves.clear();
        for (Region r : h.regions) {
            r.pending.clear();
            if (r.slot != null && r.slot.status() == AirflowRuntime.Status.RUNNING) {
                r.slot.requestSave();
                h.awaitSaves.add(r.slot);
            }
        }
        h.saveAskedAt = level.getGameTime();
    }

    private void advanceRebuild(Hull h, long now) {
        if (!h.awaitSaves.isEmpty() && now - h.saveAskedAt >= SAVE_WAIT_TICKS) {
            h.awaitSaves.clear(); // not every save came: the plot chunks' fill in
        }
        if (!h.awaitSaves.isEmpty() || !ready(h)) {
            return;
        }
        if (layout(h, h.saves.isEmpty() ? null : List.copyOf(h.saves), now)) {
            h.rebuilds++;
            rebuilt++;
        }
    }

    /**
     * Works out the ship's layout (decision 18: once per geometry) and builds its regions in it: the regions it has
     * already are built again in their slots' places, in order, from {@code saves} (null: their plot chunks'); any
     * past the new layout's count retire; new ones open. False if a section isn't cached (the next tick tries again).
     */
    private boolean layout(Hull h, List<AirflowSaved.Tile> saves, long now) {
        AirflowCells.Table table = AirflowCells.table();
        AirflowSections.Codes[] codes = codes(h.sections);
        byte[] kinds = AirflowShipCells.kinds(h.w, codes, table);
        if (kinds == null) {
            return false;
        }
        boolean[] mask = AirflowShipCells.outside(h.w, h.bounds, kinds);
        List<int[]> boxes;
        int tiles = 1, kept = 1;
        if (!AirflowShipCells.tooBig(h.w)) {
            boxes = List.of(h.w.clone());
        } else {
            boolean[] simulated = AirflowShipCells.simulated(kinds, mask);
            List<int[]> all = AirflowShipCells.tiles(h.w, level.getMinBuildHeight(), level.getMaxBuildHeight());
            boolean[] keep = new boolean[all.size()];
            kept = 0;
            for (int i = 0; i < keep.length; i++) {
                keep[i] = AirflowShipCells.any(simulated, h.w, all.get(i));
                kept += keep[i] ? 1 : 0;
            }
            tiles = all.size();
            AirflowMerge.Mode mode = mergeForTests != null ? mergeForTests : WeatherConfig.airflowMergeTiles();
            boxes = AirflowShipCells.group(all, keep, simulated, h.w, mode);
        }
        h.mask = mask;
        int gen = h.gen + 1;
        List<Region> next = new ArrayList<>(boxes.size());
        List<AirflowRuntime.Factory> factories = new ArrayList<>(boxes.size());
        for (int i = 0; i < boxes.size(); i++) {
            Region r = i < h.regions.size() ? h.regions.get(i) : new Region(nextId++, h);
            place(r, boxes.get(i));
            next.add(r);
        }
        for (Region r : next) {
            AirflowRuntime.Factory f = factory(h, r, saves, gen);
            if (f == null) {
                return false;
            }
            factories.add(f);
        }
        for (int i = h.regions.size() - 1; i >= next.size(); i--) {
            retire(h.regions.remove(i));
        }
        for (int i = 0; i < next.size(); i++) {
            Region r = next.get(i);
            if (r.slot == null) {
                r.slot = runtime.create(factories.get(i));
                h.regions.add(r);
                opened++;
            } else {
                r.slot = runtime.replace(r.slot, factories.get(i));
            }
            slots.add(r.slot);
            r.gen = gen;
            r.retryAt = -1;
            r.built = now;
            r.pending.clear();
        }
        h.gen = gen;
        h.tiles = tiles;
        h.kept = kept;
        h.built = true;
        h.rebuild = false;
        h.awaitSaves.clear();
        h.saves.clear();
        if (h.oldSections != null) {
            for (long s : h.oldSections) {
                sections.release(s);
            }
            h.oldSections = null;
        }
        return true;
    }

    private static void place(Region r, int[] box) {
        r.gen = -1; // its neighbours read none of it until it runs in the new layout
        r.x0 = box[0];
        r.y0 = box[1];
        r.z0 = box[2];
        r.nx = box[3];
        r.ny = box[4];
        r.nz = box[5];
        r.sections = sectionKeys(box);
    }

    /** Builds one region again in its slot's place (it failed), from its plot chunks' saves. */
    private void replace(Hull h, Region r, long now) {
        AirflowRuntime.Factory f = factory(h, r, null, r.gen);
        if (f == null) {
            return; // a section dropped meanwhile: the next tick tries again
        }
        r.slot = runtime.replace(r.slot, f);
        slots.add(r.slot);
        r.retryAt = -1;
        r.built = now;
        r.pending.clear();
    }

    private AirflowSections.Codes[] codes(long[] keys) {
        AirflowSections.Codes[] codes = new AirflowSections.Codes[keys.length];
        for (int i = 0; i < codes.length; i++) {
            codes[i] = sections.codes(keys[i]);
        }
        return codes;
    }

    /** What the ship's air is now: the background, C, and the wind capped, m/s (plot frame). */
    public double[] airNow(Region r) {
        return airNow(r.hull);
    }

    private double[] airNow(Hull h) {
        HeatWorld.ShipAir air = HeatShips.get().shipAir(level, h.ship, List.of(), NEAR);
        double t = Temperature.at(level, BlockPos.containing(air.worldCentre()));
        double[] w = AirflowShipCells.capWind(air.windX(), air.windZ(), WeatherConfig.airflowShipWindCap());
        return new double[] {t, w[0], w[1]};
    }

    /** The ship's air, read once a tick for all its regions. */
    private double[] airNow(Hull h, long now) {
        if (h.airTick != now || h.air == null) {
            h.air = airNow(h);
            h.airTick = now;
        }
        return h.air;
    }

    /**
     * A box's sources: {cells (as doubles), watts, limits}, region cells; a driven block's power polled now (each put
     * in {@code driven}). Null if a section's sources aren't cached.
     */
    private double[][] sources(int[] box, long[] keys, Long2ObjectOpenHashMap<AirflowSources.Power> driven) {
        List<Double> cells = new ArrayList<>(), watts = new ArrayList<>(), limits = new ArrayList<>();
        driven.clear();
        for (long section : keys) {
            AirflowSections.Sources src = sections.sources(section);
            if (src == null) {
                return null;
            }
            for (int s = 0; s < src.positions().length; s++) {
                long p = src.positions()[s];
                if (src.driven().length > 0 && Arrays.stream(src.driven()).anyMatch(d -> d == p)) {
                    continue; // a driven block's whole power comes from the poll
                }
                cells.add((double) cell(box, BlockPos.of(p)));
                watts.add(src.watts()[s]);
                limits.add(src.limits()[s]);
            }
            for (long d : src.driven()) {
                BlockPos p = BlockPos.of(d);
                AirflowSources.Power power = drivenPower(p);
                driven.put(d, power);
                if (!power.isNone()) {
                    cells.add((double) cell(box, p));
                    watts.add(power.watts());
                    limits.add(power.limit());
                }
            }
        }
        return new double[][] {cells.stream().mapToDouble(Double::doubleValue).toArray(),
                watts.stream().mapToDouble(Double::doubleValue).toArray(),
                limits.stream().mapToDouble(Double::doubleValue).toArray()};
    }

    private static int[] toInts(double[] v) {
        int[] out = new int[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = (int) v[i];
        }
        return out;
    }

    /**
     * Gathers what a region is built from (server thread); null if a section isn't cached. Its slice of the ship's
     * OUTSIDE mask, its cut faces, and its neighbours: the ship's other regions of layout {@code gen} across them.
     */
    private AirflowRuntime.Factory factory(Hull h, Region r, List<AirflowSaved.Tile> saves, int gen) {
        AirflowCells.Table table = AirflowCells.table();
        AirflowSections.Codes[] codes = codes(r.sections);
        for (AirflowSections.Codes c : codes) {
            if (c == null) {
                return null;
            }
        }
        int[] box = r.box();
        boolean whole = Arrays.equals(box, h.w);
        boolean[] mask = whole ? h.mask : AirflowShipCells.slice(h.mask, h.w, box);
        List<FaceBoundary> faces = whole ? null : AirflowShipCells.cutFaces(h.mask, h.w, box);
        double[][] src = sources(box, r.sections, r.driven);
        if (src == null) {
            return null;
        }
        long now = level.getGameTime();
        double[] a = airNow(h, now);
        r.airT = a[0];
        r.sentT = a[0];
        r.sentWindX = a[1];
        r.sentWindZ = a[2];
        r.geometryChanged = false;
        r.outside = mask;
        // A rebuild's own saves, laid over the box; else what its plot chunks hold (M9d)
        AirflowSaved.Section[] over = saves != null ? over(saves, box) : chunkSaves(r);
        // The tiers (M9c): the bodies aboard are the readers
        AirflowRegionModel.Spec spec = new AirflowRegionModel.Spec(r.x0, r.y0, r.z0, r.nx, r.ny, r.nz, codes, table,
                a[0], a[1], a[2], toInts(src[0]), src[1], src[2], over, now, null, null,
                WeatherConfig.airflowHeatDiffusivity(), WeatherConfig.airflowSourceVelocityRadius(),
                WeatherConfig.airflowNearRadius(), WeatherConfig.airflowFarGate(), mask,
                faces == null || faces.isEmpty() ? null : faces);
        r.spec = spec;
        AirflowRecorder rec = recorder.get();
        if (rec != null) {
            rec.regionBuilt(dumpId(r), spec, false); // M9e
        }
        r.hadBodies = true; // a new build has none: the next send says so even if it is empty
        AirflowBorders.Neighbours neighbours = whole ? AirflowBorders.NONE : neighboursOf(h, spec, gen);
        return () -> {
            AirflowRegionModel m = AirflowRegionModel.build(spec);
            m.neighbours(neighbours);
            return m;
        };
    }

    /**
     * The ship's other regions across each side of a region built from {@code me} (M9d), read on the air thread: the
     * latest frame of each running one built in the same layout whose box touches that side, with its origin relative.
     */
    private static AirflowBorders.Neighbours neighboursOf(Hull h, AirflowRegionModel.Spec me, int gen) {
        int[] a = {me.x0(), me.y0(), me.z0(), me.nx(), me.ny(), me.nz()};
        return side -> {
            List<AirflowBorders.Beside> out = new ArrayList<>(1);
            for (Region o : h.regions) {
                if (o.gen != gen) {
                    continue;
                }
                AirflowRegionModel.Spec s = o.spec;
                AirflowRuntime.Slot slot = o.slot;
                if (s == null || s == me || slot == null || slot.status() != AirflowRuntime.Status.RUNNING) {
                    continue;
                }
                int[] b = {s.x0(), s.y0(), s.z0(), s.nx(), s.ny(), s.nz()};
                AirflowRuntime.Frame f = slot.frame();
                if (f != null && f.frame() != null && AirflowShipCells.touches(a, b, side)) {
                    out.add(new AirflowBorders.Beside(f.frame(), b[0] - a[0], b[1] - a[1], b[2] - a[2]));
                }
            }
            return out;
        };
    }

    /** Saves laid over a box: each section from the first save that holds it; null if none does. */
    private static AirflowSaved.Section[] over(List<AirflowSaved.Tile> saves, int[] box) {
        AirflowSaved.Section[] out = null;
        for (AirflowSaved.Tile t : saves) {
            AirflowSaved.Section[] o = AirflowShipCells.savedOver(t, box);
            if (o == null) {
                continue;
            }
            if (out == null) {
                out = o;
            } else {
                for (int i = 0; i < out.length; i++) {
                    if (out[i] == null) {
                        out[i] = o[i];
                    }
                }
            }
        }
        return out;
    }

    /** What the region's plot chunks hold for its sections, in its sections' order; null if nothing (M9d). */
    private AirflowSaved.Section[] chunkSaves(Region r) {
        AirflowSaved.Section[] out = new AirflowSaved.Section[r.sections.length];
        boolean any = false;
        for (int i = 0; i < out.length; i++) {
            long s = r.sections[i];
            net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.x(s),
                    SectionPos.z(s));
            if (chunk != null && chunk.hasData(AirflowContent.CHUNK_DATA)) {
                out[i] = chunk.getData(AirflowContent.CHUNK_DATA).section(SectionPos.y(s));
                any |= out[i] != null;
            }
        }
        return any ? out : null;
    }

    private static int cell(int[] box, BlockPos p) {
        return ((p.getY() - box[1]) * box[5] + p.getZ() - box[2]) * box[3] + p.getX() - box[0];
    }

    /** Sends the background and wind when either moved a step (or the geometry changed the follow weights). */
    private void weather(Hull h, Region r, long now) {
        double[] a = airNow(h, now);
        r.airT = a[0];
        boolean moved = Math.abs(a[0] - r.sentT) >= AirflowRegions.BACKGROUND_STEP;
        if (moved || r.geometryChanged
                || Math.hypot(a[1] - r.sentWindX, a[2] - r.sentWindZ) >= AirflowRegions.WIND_STEP) {
            if (moved) {
                r.sentT = a[0];
            }
            r.sentWindX = a[1];
            r.sentWindZ = a[2];
            r.geometryChanged = false;
            AirflowRegionModel.Weather sent = new AirflowRegionModel.Weather(r.sentT, r.sentWindX, r.sentWindZ);
            r.slot.post(sent);
            AirflowRecorder rec = recorder.get();
            if (rec != null) {
                rec.weatherSent(dumpId(r), sent); // M9e
            }
        }
    }

    /**
     * Sends a running region the body heat of the players and stand-ins aboard in its box (M9c), as the world's tiles
     * do ({@code AirflowRegions.bodies}): each body's middle, 0.9 above its feet, in the plot.
     */
    private void bodies(Region r) {
        AirflowRegionModel.Spec s = r.spec;
        List<Double> xyzw = new ArrayList<>();
        for (ServerPlayer p : level.players()) {
            if (!p.isSpectator()) {
                body(s, p.position().add(0, 0.9, 0), xyzw);
            }
        }
        for (Vec3 at : standIns.get()) {
            body(s, at.add(0, 0.9, 0), xyzw);
        }
        if (!xyzw.isEmpty() || r.hadBodies) {
            r.hadBodies = !xyzw.isEmpty();
            r.bodiesSent = xyzw.size() / 4;
            double[] packed = xyzw.stream().mapToDouble(Double::doubleValue).toArray();
            r.slot.post(new AirflowRegionModel.Bodies(packed));
            AirflowRecorder rec = recorder.get();
            if (rec != null) {
                rec.bodiesSent(dumpId(r), packed); // M9e
            }
        }
    }

    /** Adds a body at world (or plot) point {@code at} if it is in the region's box, region-relative. */
    private void body(AirflowRegionModel.Spec s, Vec3 at, List<Double> xyzw) {
        Vec3 plot = Ships.get().inPlot(level, BlockPos.containing(at)) ? at
                : Ships.get().plotPoint(level, at.x, at.y, at.z);
        if (plot == null) {
            return;
        }
        double x = plot.x - s.x0(), y = plot.y - s.y0(), z = plot.z - s.z0();
        if (x >= 0 && y >= 0 && z >= 0 && x < s.nx() && y < s.ny() && z < s.nz()) {
            xyzw.add(x);
            xyzw.add(y);
            xyzw.add(z);
            xyzw.add(AirflowSources.PLAYER_WATTS);
        }
    }

    /** A driven block's whole power now: its state's part and its drivers' (server thread). */
    private AirflowSources.Power drivenPower(BlockPos p) {
        net.minecraft.world.level.block.state.BlockState state = level.getBlockState(p);
        AirflowSources.Power byState = AirflowSources.power(state), byDriver = AirflowSources.driven(level, p, state);
        double watts = byState.watts() + byDriver.watts();
        double limit = Double.isNaN(byDriver.limit()) ? byState.limit() : byDriver.limit();
        return watts == 0 ? AirflowSources.Power.NONE : new AirflowSources.Power(watts, limit);
    }

    private void pollDriven(Region r) {
        for (var e : r.driven.long2ObjectEntrySet()) {
            BlockPos p = BlockPos.of(e.getLongKey());
            AirflowSources.Power now = drivenPower(p);
            if (!now.equals(e.getValue())) {
                e.setValue(now);
                r.slot.post(new AirflowRegionModel.SourceChange(p.getX() - r.x0, p.getY() - r.y0, p.getZ() - r.z0,
                        now.watts(), now.limit()));
                AirflowRecorder rec = recorder.get();
                if (rec != null) {
                    rec.sourceSent(dumpId(r), p.getX() - r.x0, p.getY() - r.y0, p.getZ() - r.z0, now.watts(),
                            now.limit()); // M9e
                }
            }
        }
    }

    /** The ship whose box holds {@code pos} and whose regions are built and not being rebuilt, or null. */
    private Hull hullAt(BlockPos pos) {
        for (Hull h : hulls) {
            int[] w = h.w;
            if (h.built && !h.rebuild && pos.getX() >= w[0] && pos.getX() < w[0] + w[3] && pos.getY() >= w[1]
                    && pos.getY() < w[1] + w[4] && pos.getZ() >= w[2] && pos.getZ() < w[2] + w[5]) {
                return h;
            }
        }
        return null;
    }

    /** The built region of {@code h} whose box holds {@code pos}, or null (a tile with no simulated air). */
    private static Region receiver(Hull h, BlockPos pos) {
        for (Region r : h.regions) {
            if (r.slot != null && r.contains(pos.getX(), pos.getY(), pos.getZ())) {
                return r;
            }
        }
        return null;
    }

    @Override
    public void cellChanged(BlockPos pos, byte before, byte after) {
        Hull h = hullAt(pos);
        if (h == null) {
            return;
        }
        h.dirty = true; // even where no region runs: the OUTSIDE set may change
        Region r = receiver(h, pos);
        if (r != null) {
            AirflowCells.Table table = AirflowCells.table();
            r.pending.add(new AirflowBatch.Change(pos.getX() - r.x0, pos.getY() - r.y0, pos.getZ() - r.z0,
                    table.cell(before), table.cell(after)));
            r.geometryChanged = true;
        }
    }

    @Override
    public void sourceChanged(BlockPos pos, double before, double after, double limit) {
        Hull h = hullAt(pos);
        Region r = h == null ? null : receiver(h, pos);
        if (r != null && !r.driven.containsKey(pos.asLong())) {
            r.pending.add(new AirflowRegionModel.SourceChange(pos.getX() - r.x0, pos.getY() - r.y0,
                    pos.getZ() - r.z0, after, limit));
            h.dirty = true;
        }
    }

    @Override
    public void drivenChanged(BlockPos pos, boolean isDriven) {
        Hull h = hullAt(pos);
        Region r = h == null ? null : receiver(h, pos);
        if (r == null) {
            return;
        }
        if (isDriven) {
            r.driven.put(pos.asLong(), AirflowSources.Power.NONE); // the next poll sends its power
        } else if (r.driven.remove(pos.asLong()) != null) {
            AirflowSources.Power byState = AirflowSources.power(level.getBlockState(pos));
            r.pending.add(new AirflowRegionModel.SourceChange(pos.getX() - r.x0, pos.getY() - r.y0,
                    pos.getZ() - r.z0, byState.watts(), byState.limit()));
            h.dirty = true;
        }
    }

    @Override
    public void sectionDropped(long section) {
        for (Hull h : List.copyOf(hulls)) {
            if (h.holds(section)) {
                retire(h); // its plot chunk unloaded (or the ship went): unsaved
            }
        }
    }
}
