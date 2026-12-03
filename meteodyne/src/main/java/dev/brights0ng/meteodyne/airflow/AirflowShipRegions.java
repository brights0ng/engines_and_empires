// Written by Claude (M9b). Edited by Claude: the readers' outside air and the region at a plot point; bodies aboard,
// the near and far tiers (M9c). Edited by Claude: saved into its plot chunks and built from them; cleared when its ship
// is removed (M9d).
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
import java.util.function.Supplier;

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
 * The air regions of ships (GreedyFluids M9 part b2; Bright's decisions 2–7, 13 and 14), beside the world's tiles
 * ({@link AirflowRegions}, which owns this manager and shares its air thread and section cache).
 * <ul>
 *   <li><b>One region per ship</b>, in its plot grid: the ship's block bounds grown by 1 on every side and rounded out
 *       to whole sections. Gravity runs along plot −y; the ship's tilt is ignored. A box past
 *       {@link #MAX_X}×{@link #MAX_Y}×{@link #MAX_Z} is skipped for now (part d).</li>
 *   <li><b>OUTSIDE:</b> the deck air and everything around the ship ({@link AirflowShipCells}), an open boundary at the
 *       background's pressure, wind and temperature. The background is uniform: no lattice, no tops, no borders.</li>
 *   <li><b>Boundary:</b> the background is Meteodyne's temperature at the ship's world centre, the wind the wind
 *       against it in its own frame ({@link HeatShips#shipAir}), its speed capped at {@code [heat] airflowShipWindCap};
 *       sent again every {@link AirflowRegions#WEATHER_TICKS} ticks when either moved a step.</li>
 *   <li><b>Life:</b> a region runs while a player is within {@link #NEAR} blocks of its ship's bounds (the nearest one
 *       owns its slot, so that player's slice pays), and retires {@link AirflowRegions#GRACE_TICKS} after the last one
 *       left; at once when its ship is removed or unloaded.</li>
 *   <li><b>Saves (M9d, decision 4):</b> as a world tile's: every {@link AirflowRegions#SAVE_TICKS}, when it retires and
 *       when the server stops, written into its plot chunks ({@link AirflowChunkData}, with the chunks); a region is
 *       built from what they hold, decayed toward the background, which is the outside air where the ship is when it
 *       opens. A ship removed for good (disassembled, landed: decision 5) has its plot chunks' saves cleared and its
 *       last save dropped, so one assembled again starts fresh. A ship unloaded keeps its last periodic save (its plot
 *       chunks are gone before a retirement's save comes back from the air thread).</li>
 *   <li><b>Edits:</b> block edits and sources in the box go to the region at the end of the tick. One that changes the
 *       bounds or the OUTSIDE set rebuilds it from its own save instead: its heat kept, its air's motion from still.</li>
 *   <li><b>Bodies (M9c):</b> every {@link AirflowRegions#WEATHER_TICKS} ticks, the players and stand-ins aboard (their
 *       body's world point carried into the plot, {@code Ships.plotPoint}; one kept in the plot as it is) heat the
 *       region at {@link AirflowSources#PLAYER_WATTS} each, as in the world's tiles, and are its readers: the near and
 *       far tiers ({@code [heat] airflowNearRadius}, {@code airflowFarGate}) as the world's tiles have them, every cell
 *       far until the first bodies come.</li>
 * </ul>
 */
public final class AirflowShipRegions implements AirflowSections.Listener {

    /** A player this close to a ship's bounds keeps its region running, blocks (decision 4). */
    public static final double NEAR = 16;
    /** The largest box b2 runs, cells (part d takes the rest). */
    public static final int MAX_X = AirflowShipCells.MAX_X, MAX_Y = AirflowShipCells.MAX_Y,
            MAX_Z = AirflowShipCells.MAX_Z;
    /** How often ships are matched to players and their bounds read, ticks. */
    static final int SCAN_TICKS = AirflowRegions.WEATHER_TICKS;
    /** How long a rebuild waits for the old region's save before starting fresh, ticks. */
    static final long SAVE_WAIT_TICKS = 100;
    /** The owner game tests keep a ship's region with. */
    static final UUID TEST_KEEPER = UUID.nameUUIDFromBytes("meteodyne:airflow-ship-test".getBytes());

    /** One ship's region. */
    public static final class Region {
        private final int id;
        private final Object ship;
        private int x0, y0, z0, nx, ny, nz;
        private long[] sections;
        private long[] oldSections;
        private int[] bounds;
        private boolean[] outside;
        private AirflowRuntime.Slot slot;
        private boolean near;
        private UUID owner;
        private UUID ownerSent;
        private AirflowRuntime.Slot ownerSlot;
        private long emptySince = -1, built = -1, retryAt = -1;
        private double sentT = Double.NaN, sentWindX, sentWindZ;
        private double airT = Double.NaN;
        private boolean hadBodies;
        private int bodiesSent;
        private boolean geometryChanged;
        private final Long2ObjectOpenHashMap<AirflowSources.Power> driven = new Long2ObjectOpenHashMap<>();
        private final List<Object> pending = new ArrayList<>();
        private boolean dirty;
        private boolean rebuild, awaitSave;
        private long saveAskedAt;
        private AirflowSaved.Tile saved;
        private int rebuilds;
        private AirflowRegionModel.Spec spec;

        private Region(int id, Object ship) {
            this.id = id;
            this.ship = ship;
        }

        public int id() {
            return id;
        }

        public Object ship() {
            return ship;
        }

        /** The box: {x0, y0, z0, nx, ny, nz}, plot blocks. */
        public int[] box() {
            return new int[] {x0, y0, z0, nx, ny, nz};
        }

        /** The ship's block bounds the region was last built or checked with, plot blocks, inclusive. */
        public int[] bounds() {
            return bounds.clone();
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
            return near;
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

        /** Rebuilds from an edit to its bounds or OUTSIDE set so far. */
        public int rebuilds() {
            return rebuilds;
        }

        /** Whether a rebuild is waiting (for the old region's save or its sections). */
        public boolean rebuilding() {
            return rebuild;
        }

        public boolean contains(int x, int y, int z) {
            return x >= x0 && x < x0 + nx && y >= y0 && y < y0 + ny && z >= z0 && z < z0 + nz;
        }

        private boolean holds(long section) {
            for (long s : sections) {
                if (s == section) {
                    return true;
                }
            }
            return false;
        }
    }

    private final ServerLevel level;
    private final AirflowRuntime runtime;
    private final AirflowSections sections;
    /** The stand-ins' world positions (the world's manager keeps them). */
    private final Supplier<List<Vec3>> standIns;
    private final List<Region> regions = new ArrayList<>();
    private final Map<Object, Region> byShip = new IdentityHashMap<>();
    /** Every slot made here, until the runtime and its save queue let it go: their saves are not the world's. */
    private final Set<AirflowRuntime.Slot> slots = Collections.newSetFromMap(new WeakHashMap<>());
    /** The slots of ships removed for good: their last save is dropped, not written (M9d). */
    private final Set<AirflowRuntime.Slot> dropped = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Object> skipped = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Object> keptForTests = Collections.newSetFromMap(new IdentityHashMap<>());
    private int nextId = 1;
    private long opened, retired, rebuilt, removedRetired, graceRetired, cleared;

    AirflowShipRegions(ServerLevel level, AirflowRuntime runtime, AirflowSections sections,
                       Supplier<List<Vec3>> standIns) {
        this.level = level;
        this.runtime = runtime;
        this.sections = sections;
        this.standIns = standIns;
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

    /** The running regions. */
    public List<Region> regions() {
        return Collections.unmodifiableList(regions);
    }

    /** The ship's region, or null. */
    public Region regionOf(Object ship) {
        return byShip.get(ship);
    }

    /**
     * The region whose box holds plot point (x, y, z), or null (M9c). Its slot may not be running yet; a reader
     * checks.
     */
    public Region regionAt(double x, double y, double z) {
        int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
        for (Region r : regions) {
            if (r.contains(bx, by, bz)) {
                return r;
            }
        }
        return null;
    }

    /**
     * Regions opened, retired (of them: ships removed or unloaded, graces run out), rebuilt by edits, and plot chunks
     * whose saves were cleared (M9d) so far.
     */
    public long[] counts() {
        return new long[] {opened, retired, removedRetired, graceRetired, rebuilt, cleared};
    }

    /** Game tests: keeps a ship's region running as a player beside it would (false: lets it go into its grace). */
    public void keepForTests(Object ship, boolean keep) {
        if (keep) {
            keptForTests.add(ship);
        } else {
            keptForTests.remove(ship);
        }
    }

    /** One server tick (from {@link AirflowRegions#tick}). */
    void tick(long now) {
        if (now % SCAN_TICKS == 0) {
            scan(now);
        }
        for (Region r : List.copyOf(regions)) {
            service(r, now);
        }
    }

    /**
     * Retires every region (the manager is stopping; the air thread has packed their saves, which the manager has
     * written).
     */
    void stop() {
        HeatShips.get().watchRemovals(level, null);
        for (Region r : List.copyOf(regions)) {
            retire(r);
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
        for (Region r : regions) {
            if (r.awaitSave && r.slot == s.slot()) {
                r.saved = s.tile();
                r.awaitSave = false;
            }
        }
        return SaveFate.WRITE;
    }

    /**
     * A ship removed for good (M9d, decision 5): its region retired, its last save dropped, and its plot chunks' saves
     * cleared, so a ship assembled again in that plot starts fresh. Server thread, before Sable removes it.
     */
    private void removed(Object ship) {
        Region r = byShip.get(ship);
        if (r != null) {
            if (r.slot != null) {
                dropped.add(r.slot);
            }
            retire(r);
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

    /** Matches ships to the players near them, opens and closes regions, and notes ships whose bounds moved. */
    private void scan(long now) {
        HeatShips ships = HeatShips.get();
        List<Object> all = ships.ships(level);
        Set<Object> present = Collections.newSetFromMap(new IdentityHashMap<>());
        present.addAll(all);
        for (Region r : List.copyOf(regions)) {
            if (!present.contains(r.ship)) {
                retire(r); // removed or disassembled: at once, unsaved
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
            Region r = byShip.get(ship);
            if (nearest == null && !kept) {
                if (r != null) {
                    r.near = false;
                    r.owner = null;
                }
                continue;
            }
            if (r == null) {
                r = open(ship);
                if (r == null) {
                    continue;
                }
            }
            r.near = true;
            r.owner = nearest != null ? nearest.getUUID() : TEST_KEEPER;
            int[] b = ships.plotBounds(ship);
            if (!Arrays.equals(b, r.bounds)) {
                r.dirty = true;
            }
        }
    }

    /** Opens a ship's region (its sections wanted), or null if it has no blocks or its box is past b2's. */
    private Region open(Object ship) {
        int[] b = HeatShips.get().plotBounds(ship);
        if (b == null) {
            return null;
        }
        int[] box = AirflowShipCells.box(b);
        if (!fits(ship, box)) {
            return null;
        }
        Region r = new Region(nextId++, ship);
        place(r, box);
        r.bounds = b;
        for (long s : r.sections) {
            sections.want(s);
        }
        regions.add(r);
        byShip.put(ship, r);
        opened++;
        return r;
    }

    /** Whether b2 runs a box: not too big (logged once per ship), inside the build height. */
    private boolean fits(Object ship, int[] box) {
        if (AirflowShipCells.tooBig(box)) {
            if (skipped.add(ship)) {
                Meteodyne.LOGGER.debug("Airflow: ship box {}×{}×{} is past {}×{}×{}; not simulated until part d",
                        box[3], box[4], box[5], MAX_X, MAX_Y, MAX_Z);
            }
            return false;
        }
        return box[1] >> 4 >= level.getMinSection() && (box[1] + box[4]) >> 4 <= level.getMaxSection();
    }

    private static void place(Region r, int[] box) {
        r.x0 = box[0];
        r.y0 = box[1];
        r.z0 = box[2];
        r.nx = box[3];
        r.ny = box[4];
        r.nz = box[5];
        r.sections = sectionKeys(box);
    }

    private void retire(Region r) {
        if (!regions.remove(r)) {
            return;
        }
        byShip.remove(r.ship, r);
        if (r.slot != null) {
            runtime.retire(r.slot);
        }
        for (long s : r.sections) {
            sections.release(s);
        }
        if (r.oldSections != null) {
            for (long s : r.oldSections) {
                sections.release(s);
            }
        }
        retired++;
    }

    private boolean ready(Region r) {
        for (long s : r.sections) {
            if (!sections.ready(s)) {
                return false;
            }
        }
        return true;
    }

    private void service(Region r, long now) {
        if (r.slot != null && (r.ownerSent != r.owner || r.ownerSlot != r.slot)) {
            r.slot.owners(r.owner == null ? new UUID[0] : new UUID[] {r.owner}); // M8f f2: that player's slice pays
            r.ownerSent = r.owner;
            r.ownerSlot = r.slot;
        }
        if (r.near) {
            r.emptySince = -1;
        } else if (r.emptySince < 0) {
            r.emptySince = now;
        } else if (now - r.emptySince >= AirflowRegions.GRACE_TICKS) {
            retire(r);
            graceRetired++;
            return;
        }
        if (r.slot == null) {
            if (ready(r)) {
                AirflowRuntime.Factory f = factory(r, null);
                if (f != null) {
                    r.slot = runtime.create(f);
                    slots.add(r.slot);
                    r.built = now;
                    r.pending.clear();
                    r.dirty = false;
                }
            }
            return;
        }
        if (r.dirty && !r.rebuild) {
            check(r);
            if (!regions.contains(r)) {
                return;
            }
        }
        if (r.rebuild) {
            advanceRebuild(r, now);
            return;
        }
        switch (r.slot.status()) {
            case FAILED -> {
                if (r.slot.diverged()) {
                    // its values ran away: built again at once, fresh (nothing of a ship is saved in b2)
                    Meteodyne.LOGGER.warn("Airflow: ship region {} ran away ({}); it is built again fresh", r.id,
                            r.slot.failure());
                    replace(r, null, now);
                } else if (r.retryAt < 0) {
                    r.retryAt = now + AirflowRuntime.backoffTicks(r.slot.failures());
                } else if (now >= r.retryAt && ready(r)) {
                    replace(r, null, now);
                }
            }
            case RUNNING -> {
                if ((now - r.built) % AirflowRegions.WEATHER_TICKS == 0) {
                    weather(r);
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
     * After edits or a bounds change: reads the bounds and the OUTSIDE set again. Unchanged, the edits go to the region;
     * changed, it is rebuilt (the edits are in the codes it is rebuilt from).
     */
    private void check(Region r) {
        r.dirty = false;
        int[] b = HeatShips.get().plotBounds(r.ship);
        if (b == null) {
            retire(r);
            return;
        }
        int[] box = AirflowShipCells.box(b);
        if (box[0] != r.x0 || box[1] != r.y0 || box[2] != r.z0 || box[3] != r.nx || box[4] != r.ny
                || box[5] != r.nz) {
            if (!fits(r.ship, box)) {
                retire(r);
                return;
            }
            long[] old = r.sections;
            place(r, box);
            for (long s : r.sections) {
                sections.want(s);
            }
            if (r.oldSections == null) {
                r.oldSections = old; // released once the rebuild is running
            } else {
                for (long s : old) {
                    sections.release(s);
                }
            }
            r.bounds = b;
            startRebuild(r);
            return;
        }
        boolean[] mask = AirflowShipCells.outside(r.box(), b, codes(r), AirflowCells.table());
        r.bounds = b;
        if (mask == null || !Arrays.equals(mask, r.outside)) {
            startRebuild(r);
            return;
        }
        for (Object e : r.pending) {
            r.slot.post(e);
        }
        r.pending.clear();
    }

    private void startRebuild(Region r) {
        r.rebuild = true;
        r.pending.clear();
        r.saved = null;
        if (r.slot.status() == AirflowRuntime.Status.RUNNING) {
            r.slot.requestSave();
            r.awaitSave = true;
            r.saveAskedAt = level.getGameTime();
        }
    }

    private void advanceRebuild(Region r, long now) {
        if (r.awaitSave && now - r.saveAskedAt >= SAVE_WAIT_TICKS) {
            r.awaitSave = false; // no save came: fresh
        }
        if (r.awaitSave || !ready(r)) {
            return;
        }
        replace(r, r.saved, now);
        r.rebuilds++;
        rebuilt++;
    }

    /** Builds the region again in its slot's place, from {@code saved} (null: fresh). */
    private void replace(Region r, AirflowSaved.Tile saved, long now) {
        AirflowRuntime.Factory f = factory(r, saved);
        if (f == null) {
            return; // a section dropped meanwhile: the next tick tries again
        }
        r.slot = runtime.replace(r.slot, f);
        slots.add(r.slot);
        r.retryAt = -1;
        r.built = now;
        r.rebuild = false;
        r.awaitSave = false;
        r.saved = null;
        r.pending.clear();
        if (r.oldSections != null) {
            for (long s : r.oldSections) {
                sections.release(s);
            }
            r.oldSections = null;
        }
    }

    private AirflowSections.Codes[] codes(Region r) {
        AirflowSections.Codes[] codes = new AirflowSections.Codes[r.sections.length];
        for (int i = 0; i < codes.length; i++) {
            codes[i] = sections.codes(r.sections[i]);
        }
        return codes;
    }

    /** What the ship's air is now: the background, C, and the wind capped, m/s (plot frame). */
    public double[] airNow(Region r) {
        HeatWorld.ShipAir air = HeatShips.get().shipAir(level, r.ship, List.of(), NEAR);
        double t = Temperature.at(level, BlockPos.containing(air.worldCentre()));
        double[] w = AirflowShipCells.capWind(air.windX(), air.windZ(), WeatherConfig.airflowShipWindCap());
        return new double[] {t, w[0], w[1]};
    }

    /** Gathers what the region is built from (server thread); null if a section isn't cached. */
    private AirflowRuntime.Factory factory(Region r, AirflowSaved.Tile saved) {
        AirflowCells.Table table = AirflowCells.table();
        AirflowSections.Codes[] codes = codes(r);
        boolean[] mask = AirflowShipCells.outside(r.box(), r.bounds, codes, table);
        if (mask == null) {
            return null;
        }
        List<Integer> cells = new ArrayList<>();
        List<Double> watts = new ArrayList<>(), limits = new ArrayList<>();
        r.driven.clear();
        for (long section : r.sections) {
            AirflowSections.Sources src = sections.sources(section);
            if (src == null) {
                return null;
            }
            for (int s = 0; s < src.positions().length; s++) {
                long p = src.positions()[s];
                if (src.driven().length > 0 && Arrays.stream(src.driven()).anyMatch(d -> d == p)) {
                    continue; // a driven block's whole power comes from the poll
                }
                cells.add(cell(r, BlockPos.of(p)));
                watts.add(src.watts()[s]);
                limits.add(src.limits()[s]);
            }
            for (long d : src.driven()) {
                BlockPos p = BlockPos.of(d);
                AirflowSources.Power power = drivenPower(p);
                r.driven.put(d, power);
                if (!power.isNone()) {
                    cells.add(cell(r, p));
                    watts.add(power.watts());
                    limits.add(power.limit());
                }
            }
        }
        double[] a = airNow(r);
        r.airT = a[0];
        r.sentT = a[0];
        r.sentWindX = a[1];
        r.sentWindZ = a[2];
        r.geometryChanged = false;
        r.outside = mask;
        long now = level.getGameTime();
        // A rebuild's own save, laid over the box; else what its plot chunks hold (M9d)
        AirflowSaved.Section[] over = saved != null ? AirflowShipCells.savedOver(saved, r.box()) : chunkSaves(r);
        // The tiers (M9c): the bodies aboard are the readers
        AirflowRegionModel.Spec spec = new AirflowRegionModel.Spec(r.x0, r.y0, r.z0, r.nx, r.ny, r.nz, codes, table,
                a[0], a[1], a[2], cells.stream().mapToInt(Integer::intValue).toArray(),
                watts.stream().mapToDouble(Double::doubleValue).toArray(),
                limits.stream().mapToDouble(Double::doubleValue).toArray(), over, now, null, null,
                WeatherConfig.airflowHeatDiffusivity(), WeatherConfig.airflowSourceVelocityRadius(),
                WeatherConfig.airflowNearRadius(), WeatherConfig.airflowFarGate(), mask);
        r.spec = spec;
        r.hadBodies = true; // a new build has none: the next send says so even if it is empty
        return () -> AirflowRegionModel.build(spec);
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

    private static int cell(Region r, BlockPos p) {
        return ((p.getY() - r.y0) * r.nz + p.getZ() - r.z0) * r.nx + p.getX() - r.x0;
    }

    /** Sends the background and wind when either moved a step (or the geometry changed the follow weights). */
    private void weather(Region r) {
        double[] a = airNow(r);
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
            r.slot.post(new AirflowRegionModel.Weather(r.sentT, r.sentWindX, r.sentWindZ));
        }
    }

    /**
     * Sends a running region the body heat of the players and stand-ins aboard (M9c), as the world's tiles do
     * ({@code AirflowRegions.bodies}): each body's middle, 0.9 above its feet, in the plot.
     */
    private void bodies(Region r) {
        AirflowRegionModel.Spec s = r.spec;
        List<Double> xyzw = new ArrayList<>();
        for (ServerPlayer p : level.players()) {
            if (!p.isSpectator()) {
                body(r, s, p.position().add(0, 0.9, 0), xyzw);
            }
        }
        for (Vec3 at : standIns.get()) {
            body(r, s, at.add(0, 0.9, 0), xyzw);
        }
        if (!xyzw.isEmpty() || r.hadBodies) {
            r.hadBodies = !xyzw.isEmpty();
            r.bodiesSent = xyzw.size() / 4;
            r.slot.post(new AirflowRegionModel.Bodies(xyzw.stream().mapToDouble(Double::doubleValue).toArray()));
        }
    }

    /** Adds a body at world (or plot) point {@code at} if it is in the region's box, region-relative. */
    private void body(Region r, AirflowRegionModel.Spec s, Vec3 at, List<Double> xyzw) {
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
            }
        }
    }

    /** The built region whose box holds {@code pos} and is not being rebuilt, or null. */
    private Region receiver(BlockPos pos) {
        for (Region r : regions) {
            if (r.slot != null && !r.rebuild && r.contains(pos.getX(), pos.getY(), pos.getZ())) {
                return r;
            }
        }
        return null;
    }

    @Override
    public void cellChanged(BlockPos pos, byte before, byte after) {
        Region r = receiver(pos);
        if (r != null) {
            AirflowCells.Table table = AirflowCells.table();
            r.pending.add(new AirflowBatch.Change(pos.getX() - r.x0, pos.getY() - r.y0, pos.getZ() - r.z0,
                    table.cell(before), table.cell(after)));
            r.dirty = true;
            r.geometryChanged = true;
        }
    }

    @Override
    public void sourceChanged(BlockPos pos, double before, double after, double limit) {
        Region r = receiver(pos);
        if (r != null && !r.driven.containsKey(pos.asLong())) {
            r.pending.add(new AirflowRegionModel.SourceChange(pos.getX() - r.x0, pos.getY() - r.y0,
                    pos.getZ() - r.z0, after, limit));
            r.dirty = true;
        }
    }

    @Override
    public void drivenChanged(BlockPos pos, boolean isDriven) {
        Region r = receiver(pos);
        if (r == null) {
            return;
        }
        if (isDriven) {
            r.driven.put(pos.asLong(), AirflowSources.Power.NONE); // the next poll sends its power
        } else if (r.driven.remove(pos.asLong()) != null) {
            AirflowSources.Power byState = AirflowSources.power(level.getBlockState(pos));
            r.pending.add(new AirflowRegionModel.SourceChange(pos.getX() - r.x0, pos.getY() - r.y0,
                    pos.getZ() - r.z0, byState.watts(), byState.limit()));
            r.dirty = true;
        }
    }

    @Override
    public void sectionDropped(long section) {
        for (Region r : List.copyOf(regions)) {
            if (r.holds(section)) {
                retire(r); // its plot chunk unloaded (or the ship went): unsaved
            }
        }
    }
}
