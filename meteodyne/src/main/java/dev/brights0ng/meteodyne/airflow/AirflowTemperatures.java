// Written by Claude (GreedyFluids M7d d3); edited by Claude (M7c: the background is Temperature.at; M7e: the offset
// the readers use; M8b5a: a running tile's air is read as it is, the offset taken from the readers' own air).
// Edited by Claude: only a running tile's frame is live; a failed one's last frame may be what ran away (2026-11-21).
// Edited by Claude: a ship's region read at plot points, its offset from the ship's outside air (M9c); its saves where
// it doesn't run (M9d).
package dev.brights0ng.meteodyne.airflow;

import dev.brights0ng.meteodyne.climate.Temperature;
import dev.brights0ng.meteodyne.ships.Ships;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

/**
 * The air at a point in airflow mode (M7d d3, M7e; Bright, 2026-11-15), as an offset from Meteodyne's air temperature
 * there ({@code Temperature.at}, what the readers start from):
 * <ol>
 *   <li>{@link Source#LIVE}: the running tile's latest frame (not a failed tile's last, which may be what ran
 *       away), read as it is (M8b5a; Bright, 2026-11-17: a reading samples the air where it is, not the outside air
 *       plus the simulation's offset from its own background):
 *       the offset is the frame's air less {@code Temperature.at} at the point's block, so a reader that adds it to
 *       {@code Temperature.at} there gets the frame's air exactly, as the airflow view shows it;</li>
 *   <li>{@link Source#SAVED}: else what the point's chunk saved for that block, decayed toward the background
 *       ({@link AirflowSaved}); the air value, or the wall value for a block inside a wall;</li>
 *   <li>{@link Source#BACKGROUND}: else none (offset 0).</li>
 * </ol>
 * {@link #offset} is what the readers add to the outside air (M7e): food, ice chests included, thermometers and
 * mounted sensors ({@code MeteodyneTemperature.room}), the player's felt temperature ({@code PersonClimate}) and mobs
 * ({@code ClimateTempModifier}). Live, it computes {@code Temperature.at} at the point's block once (M8b5a); a reader
 * whose own air comes from another block (an entity's feet, its middle a block up) is off by the climate's change
 * across that block. A point inside a solid block (a chest, a barrel, an ice chest) reads the mean of the air beside it
 * while its tile runs. Server thread.
 *
 * <p><b>Ships</b> (M9c): a point in a ship's plot reads the ship's region ({@link AirflowShipRegions}), looked up by
 * its box before the world's tiles:
 * <ul>
 *   <li>LIVE: the running region's frame, the offset taken from the ship's outside air
 *       ({@link AirflowShipRegions.Region#outsideT}, {@code Temperature.at} at the ship's world centre), so a reader that
 *       adds it to its own outside air gets the frame's air up to the difference between its outside air and the
 *       ship's (the readers take theirs from the point's own block carried to the world, see below);</li>
 *   <li>in a running region, an OUTSIDE cell (the deck air and around the hull) and a block with only OUTSIDE or solid
 *       beside it: BACKGROUND (offset 0);</li>
 *   <li>where no region of the ship runs, the world's rule (M9d): SAVED from its plot chunk ({@link AirflowShipRegions}
 *       saves there), else BACKGROUND.</li>
 * </ul>
 * How each reader reaches it and adds the offset:
 * <ul>
 *   <li>block readers in the plot (thermometers and mounted sensors through {@code InstrumentReadings} and
 *       {@code ColdSweat}'s block query, food and ice chests through {@code FoodTemperature}): the plot point as it
 *       is; their outside air is {@code MeteodyneTemperature.air} (the climate at the block carried to the world) or
 *       Cold Sweat's world term ({@code Temperature.at} at it);</li>
 *   <li>people aboard ({@code PersonClimate}), instruments held aboard ({@code InstrumentReadings}) and mobs aboard
 *       ({@code ClimateTempModifier}): their world point carried into the plot ({@code Ships.plotPoint}); their outside
 *       air is the world's at their world position.</li>
 * </ul>
 */
public final class AirflowTemperatures {

    public enum Source { LIVE, SAVED, BACKGROUND }

    /** A temperature, C, where it came from, and (LIVE only) the game tick its frame stands for, else -1. */
    public record Reading(double celsius, Source source, long tick) {
    }

    /** An offset from the background, C, where it came from, and (LIVE only) its frame's tick, else -1. */
    public record Offset(double celsius, Source source, long tick) {
        static final Offset NONE = new Offset(0, Source.BACKGROUND, -1);
    }

    /**
     * The air's offset from the outside air at {@code at}, C; NaN when the engine isn't AIRFLOW or this isn't its
     * level (the caller keeps its legacy reading).
     */
    public static double offset(ServerLevel level, Vec3 at) {
        AirflowRegions regions = AirflowRegions.get();
        if (regions == null || regions.level() != level) {
            return Double.NaN;
        }
        return offset(regions, at.x, at.y, at.z).celsius();
    }

    /** The air temperature at (x, y, z), world blocks; null when the engine isn't AIRFLOW or this isn't its level. */
    public static Reading at(ServerLevel level, double x, double y, double z) {
        AirflowRegions regions = AirflowRegions.get();
        if (regions == null || regions.level() != level) {
            return null;
        }
        return at(regions, x, y, z);
    }

    static Reading at(AirflowRegions regions, double x, double y, double z) {
        AirflowShipRegions.Region ship = ship(regions, x, y, z);
        if (ship != null || inPlot(regions, x, y, z)) {
            Offset o = ship == null ? null : shipOffset(ship, x, y, z);
            if (o == null) {
                o = stored(regions, x, y, z); // M9d: no region of the ship runs
            }
            double outside = ship == null ? Double.NaN : ship.outsideT();
            if (Double.isNaN(outside)) {
                outside = plotOutside(regions, x, y, z);
            }
            return new Reading(outside + o.celsius(), o.source(), o.tick());
        }
        long[] tick = {-1};
        double live = live(regions, x, y, z, tick);
        if (!Double.isNaN(live)) {
            return new Reading(live, Source.LIVE, tick[0]);
        }
        Offset o = stored(regions, x, y, z);
        double background = Temperature.at(regions.level(), new BlockPos(Mth.floor(x), Mth.floor(y), Mth.floor(z)));
        return new Reading(background + o.celsius(), o.source(), o.tick());
    }

    static Offset offset(AirflowRegions regions, double x, double y, double z) {
        AirflowShipRegions.Region ship = ship(regions, x, y, z);
        Offset o = ship == null ? null : shipOffset(ship, x, y, z);
        if (o != null) {
            return o;
        }
        if (ship != null || inPlot(regions, x, y, z)) {
            return stored(regions, x, y, z); // M9d: no region of the ship runs: its plot chunk's save, else none
        }
        long[] tick = {-1};
        double live = live(regions, x, y, z, tick);
        if (!Double.isNaN(live)) {
            double air = Temperature.at(regions.level(), new BlockPos(Mth.floor(x), Mth.floor(y), Mth.floor(z)));
            return new Offset(live - air, Source.LIVE, tick[0]);
        }
        return stored(regions, x, y, z);
    }

    /**
     * The running tile's air at (x, y, z), C, its frame's tick in {@code tick[0]}: the frame's temperature there, or
     * inside a solid block the mean of the air cells beside it; NaN where no tile runs or no air is beside it.
     */
    private static double live(AirflowRegions regions, double x, double y, double z, long[] tick) {
        int bx = Mth.floor(x), by = Mth.floor(y), bz = Mth.floor(z);
        AirflowRegions.Region r = regions.regionAt(x, y, z);
        AirflowRuntime.Frame f = r == null || r.slot() == null
                || r.slot().status() != AirflowRuntime.Status.RUNNING ? null : r.slot().frame();
        if (f == null || f.frame() == null) {
            return Double.NaN;
        }
        tick[0] = f.tick();
        return sample(f.frame(), bx - r.x0(), by - r.y0(), bz - r.z0(), x - r.x0(), y - r.y0(), z - r.z0());
    }

    /**
     * A frame's air at region point (x, y, z) in block (cx, cy, cz): its temperature there, or inside a solid (or
     * OUTSIDE) cell the mean of the air cells beside it; NaN where no air is beside it.
     */
    private static double sample(dev.brights0ng.greedyfluids.region.AirFrame frame, int cx, int cy, int cz, double x,
                                 double y, double z) {
        if (frame.isAir(cx + 0.5, cy + 0.5, cz + 0.5)) {
            return frame.temperature(x, y, z);
        }
        double sum = 0;
        int n = 0;
        for (int[] d : FACES) {
            int ax = cx + d[0], ay = cy + d[1], az = cz + d[2];
            if (frame.isAir(ax + 0.5, ay + 0.5, az + 0.5)) {
                sum += frame.temperature(ax + 0.5, ay + 0.5, az + 0.5);
                n++;
            }
        }
        return n == 0 ? Double.NaN : sum / n;
    }

    /** The ship region whose box holds plot point (x, y, z), or null. */
    private static AirflowShipRegions.Region ship(AirflowRegions regions, double x, double y, double z) {
        AirflowShipRegions ships = regions.ships();
        return ships == null ? null : ships.regionAt(x, y, z);
    }

    /** The outside air for a plot point no running region holds: {@code Temperature.at} where its block is now. */
    private static double plotOutside(AirflowRegions regions, double x, double y, double z) {
        BlockPos p = new BlockPos(Mth.floor(x), Mth.floor(y), Mth.floor(z));
        net.minecraft.world.phys.Vec3 w = Ships.get().worldCentre(regions.level(), p);
        return Temperature.at(regions.level(), w == null ? p : BlockPos.containing(w));
    }

    private static boolean inPlot(AirflowRegions regions, double x, double y, double z) {
        return Ships.get().inPlot(regions.level(), new BlockPos(Mth.floor(x), Mth.floor(y), Mth.floor(z)));
    }

    /**
     * A ship region's offset at plot point (x, y, z): its running frame's air less the ship's outside air; none in an
     * OUTSIDE cell (the background is the air there) or where no simulated air is beside a solid block; null while it
     * isn't running (its saves are read instead, M9d). Read through the spec the running slot was built from, so a box moved for a rebuild that hasn't
     * landed yet doesn't misplace it.
     */
    private static Offset shipOffset(AirflowShipRegions.Region r, double x, double y, double z) {
        AirflowRuntime.Slot slot = r.slot();
        AirflowRegionModel.Spec spec = r.spec();
        double outside = r.outsideT();
        AirflowRuntime.Frame f = slot == null || slot.status() != AirflowRuntime.Status.RUNNING ? null : slot.frame();
        if (f == null || f.frame() == null || spec == null || Double.isNaN(outside)) {
            return null;
        }
        int cx = Mth.floor(x) - spec.x0(), cy = Mth.floor(y) - spec.y0(), cz = Mth.floor(z) - spec.z0();
        if (cx < 0 || cy < 0 || cz < 0 || cx >= spec.nx() || cy >= spec.ny() || cz >= spec.nz()) {
            return Offset.NONE;
        }
        boolean[] mask = spec.outside();
        if (mask != null && mask[(cy * spec.nz() + cz) * spec.nx() + cx]) {
            return Offset.NONE;
        }
        double air = sample(f.frame(), cx, cy, cz, x - spec.x0(), y - spec.y0(), z - spec.z0());
        return Double.isNaN(air) ? Offset.NONE : new Offset(air - outside, Source.LIVE, f.tick());
    }

    /** With no tile running there: the saved offset of the point's block, else none. */
    private static Offset stored(AirflowRegions regions, double x, double y, double z) {
        ServerLevel level = regions.level();
        int bx = Mth.floor(x), by = Mth.floor(y), bz = Mth.floor(z);
        LevelChunk chunk = level.getChunkSource().getChunkNow(bx >> 4, bz >> 4);
        if (chunk != null && chunk.hasData(AirflowContent.CHUNK_DATA)) {
            AirflowSaved.Section s = chunk.getData(AirflowContent.CHUNK_DATA).section(SectionPos.blockToSectionCoord(by));
            if (s != null) {
                int local = ((by & 15) * 16 + (bz & 15)) * 16 + (bx & 15);
                long now = level.getGameTime();
                double offset = s.offset(local, false, now);
                if (Double.isNaN(offset)) {
                    offset = s.offset(local, true, now);
                }
                if (!Double.isNaN(offset)) {
                    return new Offset(offset, Source.SAVED, -1);
                }
            }
        }
        return Offset.NONE;
    }

    private static final int[][] FACES = {{-1, 0, 0}, {1, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}};

    private AirflowTemperatures() {
    }
}
