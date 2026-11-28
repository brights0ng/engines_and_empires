// Written by Gemini.
package dev.brights0ng.empire.region;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import javax.annotation.Nullable;

import dev.brights0ng.empire.Empire;
import dev.brights0ng.empire.civilian.CivilianOccupations;
import dev.brights0ng.empire.data.EmpireRecord;
import dev.brights0ng.empire.data.EmpireSavedData;
import dev.brights0ng.empire.data.RegionRecord;
import dev.brights0ng.empire.rules.BlockKeys;
import dev.brights0ng.empire.rules.ChunkKeys;
import dev.brights0ng.empire.rules.RegionFloodFill;
import dev.brights0ng.empire.rules.RegionInvalidReason;
import dev.brights0ng.empire.rules.RegionOrigin;
import dev.brights0ng.empire.rules.RegionRules;
import dev.brights0ng.empire.rules.RegionType;
import dev.brights0ng.empire.rules.RoomLabel;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Flood-fill scanner, room manager, and validator for {@link RegionType#FISHERY} regions (Bright, 2026-11-27).
 *
 * <p>A Fishery consists of:
 * <ul>
 *   <li>{@link RoomLabel#SHED} (cap {@value RegionRules#FISHERY_SHED_MAX_BLOCKS}, anchored at a {@code minecraft:barrel},
 *       whitelisting {@code empire:region_fishery_shed} storage blocks, staked chunks required; sole room required for
 *       fishery-level validity).</li>
 *   <li>{@link RoomLabel#DOCK} (cap {@value RegionRules#FISHERY_DOCK_MAX_BLOCKS}, crafted wood/stone blocks and their
 *       variants where every block is waterlogged, borders water, or borders a waterlogged block; staked chunks
 *       required).</li>
 *   <li>{@link RoomLabel#WATERS} (auto-generated from each {@code DOCK}: connected open water within
 *       {@value RegionRules#FISHERY_WATERS_RADIUS} blocks of the dock, min {@value RegionRules#FISHERY_WATERS_MIN_BLOCKS},
 *       capped at {@value RegionRules#FISHERY_WATERS_MAX_BLOCKS} per waters room; each column must have sky access
 *       ignoring {@code DOCK} blocks only; does <em>not</em> require staked chunks).</li>
 * </ul>
 * If a {@code DOCK} cannot generate a valid {@code WATERS} room on creation, adding the dock fails; if an existing
 * {@code DOCK}'s waters later fail on rescan, that dock room is marked room-level invalid (and its waters dropped)
 * while the Fishery itself stays valid as long as it retains a {@code SHED}.
 */
public final class FisheryRegionScanner {

    /** Whitelisted blocks for {@code FISHERY} {@link RoomLabel#SHED} rooms ({@code empire:region_fishery_shed}). */
    public static final TagKey<Block> SHED_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_fishery_shed"));

    /** Whitelisted non-natural wood/stone blocks for {@code FISHERY} {@link RoomLabel#DOCK} rooms ({@code empire:region_fishery_dock}). */
    public static final TagKey<Block> DOCK_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_fishery_dock"));

    /** Hazard blocks that abort {@code FISHERY} flood fills and invalidate existing fisheries ({@code empire:region_fishery_hazards}). */
    public static final TagKey<Block> HAZARDS_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_fishery_hazards"));

    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};

    public record ScanResult(@Nullable RegionRecord region, RegionInvalidReason failure) {

        public boolean succeeded() {
            return region != null && failure == RegionInvalidReason.NONE;
        }
    }

    public record AddRoomResult(@Nullable RegionRecord.RoomRecord room, int watersBlockCount,
                                boolean merged, RegionInvalidReason failure) {

        public boolean succeeded() {
            return room != null && failure == RegionInvalidReason.NONE;
        }
    }

    public enum RemoveOutcome {
        NONE,
        REMOVED_ROOM,
        DELETED_REGION
    }

    public record RemoveRoomResult(RemoveOutcome outcome, @Nullable RoomLabel removedLabel) {
    }

    public record RescanResult(Set<Long> blocks, List<RegionRecord.RoomRecord> rooms, long seed,
                               RegionInvalidReason failure) {

        public boolean succeeded() {
            return failure == RegionInvalidReason.NONE && !blocks.isEmpty() && !rooms.isEmpty();
        }
    }

    private record WatersResult(Set<Long> blocks, RegionInvalidReason failure) {

        boolean succeeded() {
            return failure == RegionInvalidReason.NONE && blocks.size() >= RegionRules.FISHERY_WATERS_MIN_BLOCKS;
        }
    }

    /** True if {@code state} is a barrel (the home/anchor block for {@link RegionType#FISHERY}). */
    public static boolean isBarrel(BlockState state) {
        return state.is(Blocks.BARREL);
    }

    /** True if {@code state} is whitelisted for a {@code FISHERY} {@link RoomLabel#SHED} room. */
    public static boolean isShedBlock(BlockState state) {
        return state.is(SHED_TAG);
    }

    /** True if {@code state} is marked as civilian-accessible storage. */
    public static boolean isStorageBlock(BlockState state) {
        return FarmRegionScanner.isStorageBlock(state);
    }

    /** True if {@code state} is a hazard for fishery regions. */
    public static boolean isHazard(BlockState state) {
        return state.is(HAZARDS_TAG);
    }

    /**
     * True if {@code state} is a non-natural wood or stone building material (or variant such as slabs, stairs,
     * fences, trapdoors, walls, stripped wood/logs) eligible for {@link RoomLabel#DOCK} construction.
     */
    public static boolean isDockMaterial(BlockState state) {
        if (state.isAir() || isShedBlock(state) || FarmRegionScanner.isComposter(state) || isHazard(state)) {
            return false;
        }
        if (state.is(DOCK_TAG)) {
            return true;
        }
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (id != null) {
            String path = id.getPath();
            if (path.startsWith("stripped_")
                    && (path.endsWith("_log") || path.endsWith("_wood") || path.endsWith("_stem")
                    || path.endsWith("_hyphae") || path.endsWith("_block"))) {
                return true;
            }
        }
        return false;
    }

    /** True if {@code state} is explicitly waterlogged. */
    public static boolean isWaterlogged(BlockState state) {
        return state.hasProperty(BlockStateProperties.WATERLOGGED)
                && state.getValue(BlockStateProperties.WATERLOGGED);
    }

    /** True if {@code state} contains water fluid (water block, underwater plant, or waterlogged block). */
    public static boolean containsWaterFluid(BlockState state) {
        return isWaterlogged(state) || state.getFluidState().is(FluidTags.WATER);
    }

    /** True if {@code state} at {@code pos} is open water eligible to belong to a {@link RoomLabel#WATERS} room. */
    public static boolean isOpenWaterCandidate(ServerLevel level, BlockPos pos, BlockState state) {
        return state.getFluidState().is(FluidTags.WATER)
                && !isWaterlogged(state)
                && state.getCollisionShape(level, pos).isEmpty();
    }

    /**
     * True if {@code pos} is waterlogged, 6-borders a water block, or 6-borders a waterlogged block (Bright, 2026-11-27).
     */
    public static boolean hasWaterContact(Level level, BlockPos pos, BlockState state) {
        if (isWaterlogged(state)) {
            return true;
        }
        BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        for (int i = 0; i < 6; i++) {
            neighbor.set(x + DX[i], y + DY[i], z + DZ[i]);
            if (level.hasChunkAt(neighbor) && containsWaterFluid(level.getBlockState(neighbor))) {
                return true;
            }
        }
        return false;
    }

    /** True if {@code pos} is both a valid dock material and in direct water/waterlogged contact. */
    public static boolean isEligibleDockBlock(Level level, BlockPos pos, BlockState state) {
        return isDockMaterial(state) && hasWaterContact(level, pos, state);
    }

    /** Returns {@link RoomLabel#SHED} or {@link RoomLabel#DOCK} for a directly clickable fishery block, or {@code null}. */
    @Nullable
    public static RoomLabel labelForClickedBlock(Level level, BlockPos pos, BlockState state) {
        if (isShedBlock(state)) {
            return RoomLabel.SHED;
        }
        if (isEligibleDockBlock(level, pos, state)) {
            return RoomLabel.DOCK;
        }
        return null;
    }

    /** True if every chunk touched by this fishery's structural rooms ({@code SHED} and {@code DOCK}) is loaded. */
    public static boolean areStructuralChunksLoaded(ServerLevel level, RegionRecord fishery) {
        for (RegionRecord.RoomRecord room : fishery.rooms()) {
            if (room.isWaters()) {
                continue;
            }
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                long chunk = BlockKeys.chunkKey(it.nextLong());
                if (!level.hasChunk(ChunkKeys.getX(chunk), ChunkKeys.getZ(chunk))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Scans a brand-new {@link RegionType#FISHERY} seeded at a barrel at {@code start}.
     * Does not register the region in {@code data}; the caller decides whether to persist it.
     */
    public static ScanResult scanNewFishery(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                            BlockPos start, RegionOrigin origin) {
        if (!level.hasChunkAt(start) || !isBarrel(level.getBlockState(start))) {
            return new ScanResult(null, RegionInvalidReason.NO_SHED);
        }
        long chunk = ChunkKeys.pack(start.getX() >> 4, start.getZ() >> 4);
        if (!empire.state().staked().contains(chunk)) {
            return new ScanResult(null, RegionInvalidReason.UNSTAKED);
        }
        if (data.regionAt(start) != null) {
            return new ScanResult(null, RegionInvalidReason.OVERLAPS_EXISTING);
        }

        RegionFloodFill.Result fill = fillShed(
                level, data, empire,
                start.getX(), start.getY(), start.getZ(),
                null, LongSets.EMPTY_SET);
        if (!fill.succeeded()) {
            return new ScanResult(null, fill.failure());
        }

        List<Long> storage = collectStorageBlocks(level, fill.blocks());
        RegionRecord candidate = new RegionRecord(
                UUID.randomUUID(), empire.id(), RegionType.FISHERY, origin, start.asLong(), fill.blocks());
        RegionRecord.RoomRecord shed = new RegionRecord.RoomRecord(
                0, start.asLong(), fill.blocks(), EnumSet.of(RoomLabel.SHED), storage);
        candidate.setRoomRecords(List.of(shed), Set.of());
        return new ScanResult(candidate, RegionInvalidReason.NONE);
    }

    /**
     * Flood-fills a new {@link RoomLabel#SHED} or {@link RoomLabel#DOCK} room from {@code start} and adds it to
     * {@code fishery}, merging with touching existing rooms of the same label. Adding a {@code DOCK} automatically
     * generates its {@link RoomLabel#WATERS} room; if no valid {@code WATERS} can be generated, the addition fails
     * without modifying {@code fishery}.
     */
    public static AddRoomResult addRoom(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                        RegionRecord fishery, BlockPos start) {
        if (!level.hasChunkAt(start)) {
            return new AddRoomResult(null, 0, false, RegionInvalidReason.UNSTAKED);
        }
        BlockState startState = level.getBlockState(start);
        RoomLabel label = labelForClickedBlock(level, start, startState);
        if (label == null) {
            return new AddRoomResult(null, 0, false, RegionInvalidReason.TOO_SMALL);
        }
        long chunk = ChunkKeys.pack(start.getX() >> 4, start.getZ() >> 4);
        if (!empire.state().staked().contains(chunk)) {
            return new AddRoomResult(null, 0, false, RegionInvalidReason.UNSTAKED);
        }
        RegionRecord existingAtStart = data.regionAt(start);
        if (existingAtStart != null && !existingAtStart.id().equals(fishery.id())) {
            return new AddRoomResult(null, 0, false, RegionInvalidReason.OVERLAPS_EXISTING);
        }

        LongOpenHashSet otherStructureBoundary = blocksOfOtherStructure(fishery, label);
        if (otherStructureBoundary.contains(start.asLong())) {
            return new AddRoomResult(null, 0, false, RegionInvalidReason.OVERLAPS_EXISTING);
        }

        RegionFloodFill.Result fill = label == RoomLabel.SHED
                ? fillShed(level, data, empire, start.getX(), start.getY(), start.getZ(),
                        fishery.id(), otherStructureBoundary)
                : fillDock(level, data, empire, start.getX(), start.getY(), start.getZ(),
                        fishery.id(), otherStructureBoundary);
        if (!fill.succeeded()) {
            return new AddRoomResult(null, 0, false, fill.failure());
        }

        Set<Long> filled = fill.blocks();
        List<RegionRecord.RoomRecord> sheds = new ArrayList<>();
        List<RegionRecord.RoomRecord> docks = new ArrayList<>();
        boolean merged = false;
        long chosenSeed = start.asLong();
        boolean hasBarrelSeed = label == RoomLabel.SHED && isBarrel(startState);

        for (RegionRecord.RoomRecord existing : fishery.rooms()) {
            if (existing.isWaters()) {
                continue;
            }
            if (!existing.hasLabel(label)) {
                if (existing.isShed()) {
                    sheds.add(existing);
                } else if (existing.isDock()) {
                    docks.add(existing);
                }
                continue;
            }
            if (sharesAnyBlock(existing.blocks(), filled)) {
                merged = true;
                if (filled.contains(existing.seed())) {
                    BlockPos existingSeedPos = BlockPos.of(existing.seed());
                    boolean existingIsBarrel = label == RoomLabel.SHED
                            && level.hasChunkAt(existingSeedPos)
                            && isBarrel(level.getBlockState(existingSeedPos));
                    if (!hasBarrelSeed || existingIsBarrel) {
                        chosenSeed = existing.seed();
                        hasBarrelSeed = existingIsBarrel;
                    }
                }
            } else {
                if (existing.isShed()) {
                    sheds.add(existing);
                } else if (existing.isDock()) {
                    docks.add(existing);
                }
            }
        }

        int addedWatersCount = 0;
        if (label == RoomLabel.SHED) {
            List<Long> storage = collectStorageBlocks(level, filled);
            sheds.add(new RegionRecord.RoomRecord(
                    sheds.size(), chosenSeed, filled, EnumSet.of(RoomLabel.SHED), storage));
        } else {
            // Validate WATERS generation for the newly added/merged DOCK before committing.
            LongOpenHashSet allShedBlocks = collectBlockSet(sheds);
            LongOpenHashSet allDockBlocks = collectBlockSet(docks);
            for (long key : filled) {
                allDockBlocks.add(key);
            }
            WatersResult newWaters = generateWatersForDock(
                    level, data, fishery.id(), filled, allDockBlocks, allShedBlocks);
            if (!newWaters.succeeded()) {
                return new AddRoomResult(null, 0, false, newWaters.failure());
            }
            addedWatersCount = newWaters.blocks().size();
            docks.add(new RegionRecord.RoomRecord(
                    docks.size(), chosenSeed, filled, EnumSet.of(RoomLabel.DOCK), List.of(), null, true));
        }

        List<RegionRecord.RoomRecord> combined = rebuildRoomsWithWaters(level, data, fishery.id(), sheds, docks);
        Set<Long> allBlocks = unionRoomBlocks(combined);
        data.replaceRegionBlocks(fishery, allBlocks);
        fishery.setRoomRecords(combined, Set.of());
        fishery.setSeed(pickFisherySeed(level, combined, fishery.seed()));
        fishery.bumpRevision();
        data.setDirty();

        if (!fishery.valid()) {
            RegionManager.updateRegion(level, data, fishery, level.getGameTime());
        }
        return new AddRoomResult(fishery.roomAt(start), addedWatersCount, merged, RegionInvalidReason.NONE);
    }

    /**
     * Removes the room containing {@code pos} from {@code fishery}. Removing a {@code DOCK} automatically drops its
     * generated {@code WATERS}; shift-clicking a {@code WATERS} room removes the adjacent {@code DOCK}(s) that feed it.
     * Deletes {@code fishery} if no rooms remain.
     */
    public static RemoveRoomResult removeRoomAt(ServerLevel level, EmpireSavedData data, RegionRecord fishery,
                                                BlockPos pos, long gameTime) {
        RegionRecord.RoomRecord target = fishery.roomAt(pos);
        if (target == null) {
            return new RemoveRoomResult(RemoveOutcome.NONE, null);
        }
        RoomLabel removedLabel = target.isShed() ? RoomLabel.SHED
                : (target.isDock() ? RoomLabel.DOCK : (target.isWaters() ? RoomLabel.WATERS : null));

        List<RegionRecord.RoomRecord> remainingSheds = new ArrayList<>();
        List<RegionRecord.RoomRecord> remainingDocks = new ArrayList<>();
        for (RegionRecord.RoomRecord room : fishery.rooms()) {
            if (room == target || room.isWaters()) {
                continue;
            }
            if (target.isWaters() && room.isDock() && touchesWithinOne(room.blocks(), target.blocks())) {
                continue;
            }
            if (room.isShed()) {
                remainingSheds.add(room);
            } else if (room.isDock()) {
                remainingDocks.add(room);
            }
        }

        if (remainingSheds.isEmpty() && remainingDocks.isEmpty()) {
            RegionManager.detachAllInhabitants(level, data, fishery);
            CivilianOccupations.detachAllWorkers(level, data, fishery);
            data.removeRegion(fishery.id());
            return new RemoveRoomResult(RemoveOutcome.DELETED_REGION, removedLabel);
        }

        List<RegionRecord.RoomRecord> combined = rebuildRoomsWithWaters(
                level, data, fishery.id(), remainingSheds, remainingDocks);
        Set<Long> allBlocks = unionRoomBlocks(combined);
        data.replaceRegionBlocks(fishery, allBlocks);
        fishery.setRoomRecords(combined, Set.of());
        fishery.setSeed(pickFisherySeed(level, combined, fishery.seed()));
        fishery.bumpRevision();
        data.setDirty();

        RegionManager.updateRegion(level, data, fishery, gameTime);
        return new RemoveRoomResult(RemoveOutcome.REMOVED_ROOM, removedLabel);
    }

    /**
     * Auto-reshapes every {@link RoomLabel#SHED} and {@link RoomLabel#DOCK} room in {@code fishery} and regenerates
     * {@link RoomLabel#WATERS} rooms from all surviving docks.
     *
     * <p>A dock whose waters fail (< 10 sky-exposed blocks or covered) stays in the region marked room-level invalid
     * so it can recover when water/sky is repaired while the Fishery remains valid via its {@code SHED}.
     */
    public static RescanResult rescan(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                      RegionRecord fishery) {
        List<RegionRecord.RoomRecord> oldSheds = new ArrayList<>();
        List<RegionRecord.RoomRecord> oldDocks = new ArrayList<>();
        for (RegionRecord.RoomRecord room : fishery.rooms()) {
            if (room.isShed()) {
                oldSheds.add(room);
            } else if (room.isDock()) {
                oldDocks.add(room);
            }
        }

        LongOpenHashSet activeOldDockBlocks = collectActiveDockBlocks(level, oldDocks);

        // 1. Rescan SHED rooms (merging touching sheds).
        LongOpenHashSet coveredShedBlocks = new LongOpenHashSet();
        List<RegionRecord.RoomRecord> newSheds = new ArrayList<>();
        boolean allowRepairAdjacent = !fishery.valid();

        for (RegionRecord.RoomRecord oldShed : oldSheds) {
            long seed = resolveShedSeed(level, data, empire, fishery.id(), oldShed, allowRepairAdjacent);
            if (seed == Long.MIN_VALUE || coveredShedBlocks.contains(seed)) {
                continue;
            }
            if (!empire.state().staked().contains(BlockKeys.chunkKey(seed))) {
                return new RescanResult(Set.of(), List.of(), fishery.seed(), RegionInvalidReason.UNSTAKED);
            }
            RegionFloodFill.Result fill = fillShed(
                    level, data, empire,
                    BlockKeys.getX(seed), BlockKeys.getY(seed), BlockKeys.getZ(seed),
                    fishery.id(), activeOldDockBlocks);
            if (!fill.succeeded()) {
                return new RescanResult(Set.of(), List.of(), fishery.seed(), fill.failure());
            }
            for (long key : fill.blocks()) {
                coveredShedBlocks.add(key);
            }
            List<Long> storage = collectStorageBlocks(level, fill.blocks());
            newSheds.add(new RegionRecord.RoomRecord(
                    newSheds.size(), seed, fill.blocks(), EnumSet.of(RoomLabel.SHED), storage));
        }

        // Recover an INVALID(NO_SHED) fishery if a barrel is placed adjacent to an existing dock.
        if (newSheds.isEmpty() && allowRepairAdjacent && !oldDocks.isEmpty()) {
            long recoveredSeed = findAdjacentBarrel(level, data, empire, fishery.id(), oldDocks);
            if (recoveredSeed != Long.MIN_VALUE) {
                RegionFloodFill.Result fill = fillShed(
                        level, data, empire,
                        BlockKeys.getX(recoveredSeed), BlockKeys.getY(recoveredSeed), BlockKeys.getZ(recoveredSeed),
                        fishery.id(), activeOldDockBlocks);
                if (!fill.succeeded()) {
                    return new RescanResult(Set.of(), List.of(), fishery.seed(), fill.failure());
                }
                for (long key : fill.blocks()) {
                    coveredShedBlocks.add(key);
                }
                List<Long> storage = collectStorageBlocks(level, fill.blocks());
                newSheds.add(new RegionRecord.RoomRecord(
                        0, recoveredSeed, fill.blocks(), EnumSet.of(RoomLabel.SHED), storage));
            }
        }

        // 2. Rescan DOCK rooms (stopping at SHED blocks; merging touching docks).
        LongOpenHashSet coveredDockBlocks = new LongOpenHashSet();
        List<RegionRecord.RoomRecord> newDocks = new ArrayList<>();

        for (RegionRecord.RoomRecord oldDock : oldDocks) {
            long seed = resolveDockSeed(level, oldDock, coveredShedBlocks);
            if (seed == Long.MIN_VALUE) {
                // If water vanished or froze around the dock, retain the physical dock blocks as an invalid dock room
                // so the player sees the crimson dock and it auto-recovers once water returns.
                Set<Long> preservedMaterial = collectRemainingDockMaterials(level, empire, oldDock, coveredShedBlocks);
                if (!preservedMaterial.isEmpty()) {
                    long fallbackSeed = preservedMaterial.contains(oldDock.seed())
                            ? oldDock.seed()
                            : preservedMaterial.iterator().next();
                    newDocks.add(new RegionRecord.RoomRecord(
                            newDocks.size(), fallbackSeed, preservedMaterial,
                            EnumSet.of(RoomLabel.DOCK), List.of(), null, false));
                    for (long key : preservedMaterial) {
                        coveredDockBlocks.add(key);
                    }
                }
                continue;
            }
            if (coveredDockBlocks.contains(seed) || coveredShedBlocks.contains(seed)) {
                continue;
            }
            if (!empire.state().staked().contains(BlockKeys.chunkKey(seed))) {
                return new RescanResult(Set.of(), List.of(), fishery.seed(), RegionInvalidReason.UNSTAKED);
            }
            RegionFloodFill.Result fill = fillDock(
                    level, data, empire,
                    BlockKeys.getX(seed), BlockKeys.getY(seed), BlockKeys.getZ(seed),
                    fishery.id(), coveredShedBlocks);
            if (!fill.succeeded()) {
                if (fill.failure() == RegionInvalidReason.HAZARD) {
                    return new RescanResult(Set.of(), List.of(), fishery.seed(), RegionInvalidReason.HAZARD);
                }
                // Oversized dock marks that dock invalid rather than destroying the fishery's shed.
                Set<Long> preservedMaterial = collectRemainingDockMaterials(level, empire, oldDock, coveredShedBlocks);
                if (!preservedMaterial.isEmpty()) {
                    newDocks.add(new RegionRecord.RoomRecord(
                            newDocks.size(), seed, preservedMaterial,
                            EnumSet.of(RoomLabel.DOCK), List.of(), null, false));
                    for (long key : preservedMaterial) {
                        coveredDockBlocks.add(key);
                    }
                }
                continue;
            }
            for (long key : fill.blocks()) {
                coveredDockBlocks.add(key);
            }
            newDocks.add(new RegionRecord.RoomRecord(
                    newDocks.size(), seed, fill.blocks(), EnumSet.of(RoomLabel.DOCK), List.of(), null, true));
        }

        if (newSheds.isEmpty()) {
            return new RescanResult(Set.of(), List.of(), fishery.seed(), RegionInvalidReason.NO_SHED);
        }

        // 3. Regenerate WATERS rooms for every surviving dock (checking sky cover ignoring DOCK blocks only).
        List<RegionRecord.RoomRecord> combined = rebuildRoomsWithWaters(level, data, fishery.id(), newSheds, newDocks);

        // Verify no hazard sits inside or 6-adjacent to any shed or dock block.
        if (hasStructuralHazard(level, combined)) {
            return new RescanResult(Set.of(), List.of(), fishery.seed(), RegionInvalidReason.HAZARD);
        }

        Set<Long> allBlocks = unionRoomBlocks(combined);
        long newSeed = pickFisherySeed(level, combined, fishery.seed());
        return new RescanResult(allBlocks, combined, newSeed, RegionInvalidReason.NONE);
    }

    /**
     * Validates a fixed-bound {@link RegionType#FISHERY} region: checks at least one {@code SHED} room exists,
     * structural rooms ({@code SHED}, {@code DOCK}) respect caps and staked territory, no overlaps with other regions,
     * and no hazards. {@code WATERS} rooms are explicitly allowed outside staked chunks (Bright, 2026-11-27).
     */
    public static RegionInvalidReason validate(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                               RegionRecord fishery) {
        int shedCount = 0;
        for (RegionRecord.RoomRecord room : fishery.rooms()) {
            if (room.isShed()) {
                shedCount++;
                if (room.blockCount() > RegionRules.FISHERY_SHED_MAX_BLOCKS) {
                    return RegionInvalidReason.TOO_LARGE;
                }
            } else if (room.isDock()) {
                if (room.blockCount() > RegionRules.FISHERY_DOCK_MAX_BLOCKS) {
                    return RegionInvalidReason.TOO_LARGE;
                }
            } else if (room.isWaters()) {
                if (room.blockCount() > RegionRules.FISHERY_WATERS_MAX_BLOCKS) {
                    return RegionInvalidReason.TOO_LARGE;
                }
                continue;
            }
            // SHED and DOCK blocks must remain in staked empire chunks.
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                if (!empire.state().staked().contains(BlockKeys.chunkKey(key))) {
                    return RegionInvalidReason.UNSTAKED;
                }
            }
        }
        if (shedCount == 0) {
            return RegionInvalidReason.NO_SHED;
        }

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        LongIterator it = fishery.blocks().iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            RegionRecord existing = data.regionAt(key);
            if (existing != null && !existing.id().equals(fishery.id())) {
                return RegionInvalidReason.OVERLAPS_EXISTING;
            }
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            cursor.set(x, y, z);
            if (level.hasChunkAt(cursor) && isHazard(level.getBlockState(cursor))) {
                return RegionInvalidReason.HAZARD;
            }
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                if (fishery.containsBlock(BlockKeys.pack(nx, ny, nz))) {
                    continue;
                }
                neighbor.set(nx, ny, nz);
                if (level.hasChunkAt(neighbor) && isHazard(level.getBlockState(neighbor))) {
                    return RegionInvalidReason.HAZARD;
                }
            }
        }
        return RegionInvalidReason.NONE;
    }

    /**
     * Rebuilds the complete room list ({@code SHED}s, validated {@code DOCK}s, and auto-generated {@code WATERS}
     * rooms). Docks whose waters fail keep their blocks with {@code valid = false}. Touching {@code WATERS} sets
     * across multiple docks of the same fishery merge up to {@value RegionRules#FISHERY_WATERS_MAX_BLOCKS}.
     */
    private static List<RegionRecord.RoomRecord> rebuildRoomsWithWaters(ServerLevel level, EmpireSavedData data,
                                                                        UUID fisheryId,
                                                                        List<RegionRecord.RoomRecord> sheds,
                                                                        List<RegionRecord.RoomRecord> docks) {
        LongOpenHashSet allShedBlocks = collectBlockSet(sheds);
        LongOpenHashSet allDockBlocks = collectBlockSet(docks);

        List<RegionRecord.RoomRecord> validatedDocks = new ArrayList<>(docks.size());
        List<Set<Long>> watersSets = new ArrayList<>();

        for (RegionRecord.RoomRecord dock : docks) {
            if (!dock.isValid()) {
                validatedDocks.add(dock);
                continue;
            }
            WatersResult waters = generateWatersForDock(
                    level, data, fisheryId, dock.blocks(), allDockBlocks, allShedBlocks);
            if (!waters.succeeded()) {
                validatedDocks.add(dock.withValid(false));
                continue;
            }
            validatedDocks.add(dock.withValid(true));
            Set<Long> wBlocks = waters.blocks();
            // Merge with any existing WATERS set that overlaps or 6-touches (within cap).
            List<Set<Long>> nextWaters = new ArrayList<>(watersSets.size() + 1);
            Set<Long> combinedSet = new HashSet<>(wBlocks);
            for (Set<Long> prev : watersSets) {
                if (sharesOrTouches(prev, combinedSet)
                        && combinedSet.size() + prev.size() <= RegionRules.FISHERY_WATERS_MAX_BLOCKS) {
                    combinedSet.addAll(prev);
                } else {
                    // Keep sets disjoint if merging would exceed cap.
                    prev.removeAll(combinedSet);
                    if (prev.size() >= RegionRules.FISHERY_WATERS_MIN_BLOCKS) {
                        nextWaters.add(prev);
                    }
                }
            }
            nextWaters.add(combinedSet);
            watersSets = nextWaters;
        }

        List<RegionRecord.RoomRecord> combined = new ArrayList<>(sheds.size() + validatedDocks.size() + watersSets.size());
        for (RegionRecord.RoomRecord s : sheds) {
            combined.add(new RegionRecord.RoomRecord(
                    combined.size(), s.seed(), s.blocks(), s.labels(), s.storageBlocks(), null, true));
        }
        for (RegionRecord.RoomRecord d : validatedDocks) {
            combined.add(new RegionRecord.RoomRecord(
                    combined.size(), d.seed(), d.blocks(), d.labels(), List.of(), null, d.isValid()));
        }
        for (Set<Long> w : watersSets) {
            long wSeed = lowestKey(w);
            combined.add(new RegionRecord.RoomRecord(
                    combined.size(), wSeed, w, EnumSet.of(RoomLabel.WATERS), List.of(), null, true));
        }
        return combined;
    }

    /**
     * Generates a {@link RoomLabel#WATERS} block set for one {@code DOCK}: multi-source BFS outward through open water
     * up to {@value RegionRules#FISHERY_WATERS_RADIUS} blocks from {@code dockBlocks}, capped at
     * {@value RegionRules#FISHERY_WATERS_MAX_BLOCKS} blocks, requiring at least
     * {@value RegionRules#FISHERY_WATERS_MIN_BLOCKS} blocks and unobstructed sky access per column (ignoring only
     * {@code allDockBlocks}; no staked-chunk requirement).
     */
    private static WatersResult generateWatersForDock(ServerLevel level, EmpireSavedData data,
                                                      @Nullable UUID fisheryId,
                                                      Iterable<Long> dockBlocks,
                                                      LongSet allDockBlocks, LongSet allShedBlocks) {
        Set<Long> waters = new HashSet<>();
        Long2IntOpenHashMap distMap = new Long2IntOpenHashMap();
        distMap.defaultReturnValue(-1);
        Long2BooleanOpenHashMap columnSkyCache = new Long2BooleanOpenHashMap();
        ArrayDeque<Long> queue = new ArrayDeque<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        boolean sawCoveredWater = false;

        // Seed from all open water blocks 6-adjacent to any block of this dock (and water adjacent to waterlogged
        // non-dock neighbors of this dock).
        for (long dockKey : dockBlocks) {
            int x = BlockKeys.getX(dockKey);
            int y = BlockKeys.getY(dockKey);
            int z = BlockKeys.getZ(dockKey);
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                long nKey = BlockKeys.pack(nx, ny, nz);
                if (allDockBlocks.contains(nKey) || allShedBlocks.contains(nKey) || distMap.containsKey(nKey)) {
                    continue;
                }
                cursor.set(nx, ny, nz);
                if (!level.hasChunkAt(cursor)) {
                    continue;
                }
                BlockState state = level.getBlockState(cursor);
                if (isHazard(state)) {
                    return new WatersResult(Set.of(), RegionInvalidReason.HAZARD);
                }
                if (isWaterlogged(state)) {
                    // Waterlogged non-dock neighbor: check its 6-neighbors at distance 2 so connected open water seeds.
                    for (int j = 0; j < 6; j++) {
                        int wx = nx + DX[j];
                        int wy = ny + DY[j];
                        int wz = nz + DZ[j];
                        long wKey = BlockKeys.pack(wx, wy, wz);
                        if (allDockBlocks.contains(wKey) || allShedBlocks.contains(wKey) || distMap.containsKey(wKey)) {
                            continue;
                        }
                        cursor.set(wx, wy, wz);
                        if (!level.hasChunkAt(cursor)) {
                            continue;
                        }
                        BlockState wState = level.getBlockState(cursor);
                        if (!isOpenWaterCandidate(level, cursor, wState)) {
                            continue;
                        }
                        RegionRecord owner = data.regionAt(wKey);
                        if (owner != null && !owner.id().equals(fisheryId)) {
                            continue;
                        }
                        if (!hasWatersSkyAccess(level, wx, wy, wz, allDockBlocks, columnSkyCache)) {
                            sawCoveredWater = true;
                            continue;
                        }
                        distMap.put(wKey, 2);
                        queue.add(wKey);
                    }
                    continue;
                }
                if (!isOpenWaterCandidate(level, cursor, state)) {
                    continue;
                }
                RegionRecord owner = data.regionAt(nKey);
                if (owner != null && !owner.id().equals(fisheryId)) {
                    continue;
                }
                if (!hasWatersSkyAccess(level, nx, ny, nz, allDockBlocks, columnSkyCache)) {
                    sawCoveredWater = true;
                    continue;
                }
                distMap.put(nKey, 1);
                queue.add(nKey);
            }
        }

        while (!queue.isEmpty() && waters.size() < RegionRules.FISHERY_WATERS_MAX_BLOCKS) {
            long curKey = queue.poll();
            int curDist = distMap.get(curKey);
            waters.add(curKey);
            if (waters.size() >= RegionRules.FISHERY_WATERS_MAX_BLOCKS || curDist >= RegionRules.FISHERY_WATERS_RADIUS) {
                continue;
            }
            int x = BlockKeys.getX(curKey);
            int y = BlockKeys.getY(curKey);
            int z = BlockKeys.getZ(curKey);
            int nextDist = curDist + 1;
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                long nKey = BlockKeys.pack(nx, ny, nz);
                if (distMap.containsKey(nKey) || allDockBlocks.contains(nKey) || allShedBlocks.contains(nKey)) {
                    continue;
                }
                cursor.set(nx, ny, nz);
                if (!level.hasChunkAt(cursor)) {
                    continue;
                }
                BlockState state = level.getBlockState(cursor);
                if (isHazard(state)) {
                    return new WatersResult(Set.of(), RegionInvalidReason.HAZARD);
                }
                if (!isOpenWaterCandidate(level, cursor, state)) {
                    continue;
                }
                RegionRecord owner = data.regionAt(nKey);
                if (owner != null && !owner.id().equals(fisheryId)) {
                    continue;
                }
                if (!hasWatersSkyAccess(level, nx, ny, nz, allDockBlocks, columnSkyCache)) {
                    sawCoveredWater = true;
                    continue;
                }
                distMap.put(nKey, nextDist);
                queue.add(nKey);
            }
        }

        if (waters.size() < RegionRules.FISHERY_WATERS_MIN_BLOCKS) {
            return new WatersResult(Set.of(),
                    sawCoveredWater ? RegionInvalidReason.WATERS_COVERED : RegionInvalidReason.NO_WATERS);
        }
        return new WatersResult(waters, RegionInvalidReason.NONE);
    }

    /**
     * Checks whether the water column containing {@code (x, y, z)} has sky access, ignoring ONLY blocks in
     * {@code dockBlocks} (and open water/air within the water column itself; Bright, 2026-11-27).
     */
    public static boolean hasWatersSkyAccess(ServerLevel level, int x, int y, int z, LongSet dockBlocks) {
        return hasWatersSkyAccess(level, x, y, z, dockBlocks, null);
    }

    private static boolean hasWatersSkyAccess(ServerLevel level, int x, int y, int z,
                                              LongSet dockBlocks, @Nullable Long2BooleanOpenHashMap columnCache) {
        long colKey = ChunkKeys.pack(x, z);
        if (columnCache != null && columnCache.containsKey(colKey)) {
            return columnCache.get(colKey);
        }
        int topY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
        boolean open = true;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int cy = y + 1; cy < topY; cy++) {
            if (dockBlocks.contains(BlockKeys.pack(x, cy, z))) {
                continue;
            }
            cursor.set(x, cy, z);
            BlockState above = level.getBlockState(cursor);
            if (above.isAir()) {
                continue;
            }
            if (isOpenWaterCandidate(level, cursor, above)) {
                continue;
            }
            // Any other motion-blocking / fluid-bearing block (roof, glass, leaves, bridge, shed, etc.) blocks sky.
            if (above.blocksMotion() || !above.getFluidState().isEmpty()) {
                open = false;
                break;
            }
        }
        if (columnCache != null) {
            columnCache.put(colKey, open);
        }
        return open;
    }

    private static RegionFloodFill.Result fillShed(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                                   int startX, int startY, int startZ,
                                                   @Nullable UUID ignoreRegionId, LongSet otherBoundary) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        return RegionFloodFill.fill(
                startX, startY, startZ, RegionRules.FISHERY_SHED_MAX_BLOCKS,
                (x, y, z) -> {
                    cursor.set(x, y, z);
                    if (!level.hasChunkAt(cursor)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    BlockState state = level.getBlockState(cursor);
                    if (isHazard(state)) {
                        return RegionFloodFill.Cell.HAZARD;
                    }
                    long chunk = ChunkKeys.pack(x >> 4, z >> 4);
                    if (!empire.state().staked().contains(chunk)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    long key = BlockKeys.pack(x, y, z);
                    RegionRecord existing = data.regionAt(key);
                    if (existing != null && !existing.id().equals(ignoreRegionId)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    if (otherBoundary.contains(key)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    return isShedBlock(state) ? RegionFloodFill.Cell.INCLUDE : RegionFloodFill.Cell.BOUNDARY;
                });
    }

    private static RegionFloodFill.Result fillDock(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                                   int startX, int startY, int startZ,
                                                   @Nullable UUID ignoreRegionId, LongSet otherBoundary) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        return RegionFloodFill.fill(
                startX, startY, startZ, RegionRules.FISHERY_DOCK_MAX_BLOCKS,
                (x, y, z) -> {
                    cursor.set(x, y, z);
                    if (!level.hasChunkAt(cursor)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    BlockState state = level.getBlockState(cursor);
                    if (isHazard(state)) {
                        return RegionFloodFill.Cell.HAZARD;
                    }
                    long chunk = ChunkKeys.pack(x >> 4, z >> 4);
                    if (!empire.state().staked().contains(chunk)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    long key = BlockKeys.pack(x, y, z);
                    RegionRecord existing = data.regionAt(key);
                    if (existing != null && !existing.id().equals(ignoreRegionId)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    if (otherBoundary.contains(key)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    return isEligibleDockBlock(level, cursor, state)
                            ? RegionFloodFill.Cell.INCLUDE
                            : RegionFloodFill.Cell.BOUNDARY;
                });
    }

    private static long resolveShedSeed(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                        UUID fisheryId, RegionRecord.RoomRecord oldShed, boolean allowAdjacentRecovery) {
        long currentSeed = oldShed.seed();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(
                BlockKeys.getX(currentSeed), BlockKeys.getY(currentSeed), BlockKeys.getZ(currentSeed));
        if (level.hasChunkAt(cursor)) {
            BlockState seedState = level.getBlockState(cursor);
            if (isBarrel(seedState) || isShedBlock(seedState)) {
                return currentSeed;
            }
        }
        long barrel = Long.MAX_VALUE;
        boolean foundBarrel = false;
        long anyShed = Long.MAX_VALUE;
        boolean foundAny = false;
        LongIterator it = oldShed.blocks().iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
            if (!level.hasChunkAt(cursor)) {
                continue;
            }
            BlockState state = level.getBlockState(cursor);
            if (isBarrel(state) && (!foundBarrel || key < barrel)) {
                barrel = key;
                foundBarrel = true;
            }
            if (isShedBlock(state) && (!foundAny || key < anyShed)) {
                anyShed = key;
                foundAny = true;
            }
        }
        if (foundBarrel) {
            return barrel;
        }
        if (foundAny) {
            return anyShed;
        }
        if (allowAdjacentRecovery) {
            return findAdjacentBarrel(level, data, empire, fisheryId, List.of(oldShed));
        }
        return Long.MIN_VALUE;
    }

    private static long findAdjacentBarrel(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                           UUID fisheryId, List<RegionRecord.RoomRecord> rooms) {
        BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        long best = Long.MAX_VALUE;
        boolean found = false;
        for (RegionRecord.RoomRecord room : rooms) {
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                int x = BlockKeys.getX(key);
                int y = BlockKeys.getY(key);
                int z = BlockKeys.getZ(key);
                for (int i = 0; i < 6; i++) {
                    int nx = x + DX[i];
                    int ny = y + DY[i];
                    int nz = z + DZ[i];
                    long nKey = BlockKeys.pack(nx, ny, nz);
                    if (!empire.state().staked().contains(BlockKeys.chunkKey(nKey))) {
                        continue;
                    }
                    RegionRecord existing = data.regionAt(nKey);
                    if (existing != null && !existing.id().equals(fisheryId)) {
                        continue;
                    }
                    neighbor.set(nx, ny, nz);
                    if (level.hasChunkAt(neighbor) && isBarrel(level.getBlockState(neighbor))) {
                        if (!found || nKey < best) {
                            best = nKey;
                            found = true;
                        }
                    }
                }
            }
        }
        return found ? best : Long.MIN_VALUE;
    }

    private static long resolveDockSeed(ServerLevel level, RegionRecord.RoomRecord oldDock, LongSet shedBoundary) {
        long currentSeed = oldDock.seed();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(
                BlockKeys.getX(currentSeed), BlockKeys.getY(currentSeed), BlockKeys.getZ(currentSeed));
        if (!shedBoundary.contains(currentSeed) && level.hasChunkAt(cursor)
                && isEligibleDockBlock(level, cursor, level.getBlockState(cursor))) {
            return currentSeed;
        }
        long best = Long.MAX_VALUE;
        boolean found = false;
        LongIterator it = oldDock.blocks().iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            if (shedBoundary.contains(key)) {
                continue;
            }
            cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
            if (level.hasChunkAt(cursor) && isEligibleDockBlock(level, cursor, level.getBlockState(cursor))) {
                if (!found || key < best) {
                    best = key;
                    found = true;
                }
            }
        }
        return found ? best : Long.MIN_VALUE;
    }

    private static Set<Long> collectRemainingDockMaterials(ServerLevel level, EmpireRecord empire,
                                                           RegionRecord.RoomRecord oldDock, LongSet shedBoundary) {
        Set<Long> out = new HashSet<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        LongIterator it = oldDock.blocks().iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            if (shedBoundary.contains(key) || !empire.state().staked().contains(BlockKeys.chunkKey(key))) {
                continue;
            }
            cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
            if (level.hasChunkAt(cursor) && isDockMaterial(level.getBlockState(cursor))) {
                out.add(key);
            }
        }
        return out;
    }

    private static LongOpenHashSet collectActiveDockBlocks(ServerLevel level, List<RegionRecord.RoomRecord> oldDocks) {
        LongOpenHashSet active = new LongOpenHashSet();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (RegionRecord.RoomRecord room : oldDocks) {
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
                if (level.hasChunkAt(cursor) && isDockMaterial(level.getBlockState(cursor))) {
                    active.add(key);
                }
            }
        }
        return active;
    }

    private static boolean hasStructuralHazard(ServerLevel level, List<RegionRecord.RoomRecord> rooms) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        for (RegionRecord.RoomRecord room : rooms) {
            if (room.isWaters()) {
                continue;
            }
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                int x = BlockKeys.getX(key);
                int y = BlockKeys.getY(key);
                int z = BlockKeys.getZ(key);
                cursor.set(x, y, z);
                if (level.hasChunkAt(cursor) && isHazard(level.getBlockState(cursor))) {
                    return true;
                }
                for (int i = 0; i < 6; i++) {
                    neighbor.set(x + DX[i], y + DY[i], z + DZ[i]);
                    if (level.hasChunkAt(neighbor) && isHazard(level.getBlockState(neighbor))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static long pickFisherySeed(ServerLevel level, List<RegionRecord.RoomRecord> rooms, long fallback) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (RegionRecord.RoomRecord room : rooms) {
            if (!room.isShed()) {
                continue;
            }
            long s = room.seed();
            cursor.set(BlockKeys.getX(s), BlockKeys.getY(s), BlockKeys.getZ(s));
            if (level.hasChunkAt(cursor) && isBarrel(level.getBlockState(cursor))) {
                return s;
            }
        }
        for (RegionRecord.RoomRecord room : rooms) {
            if (room.isShed()) {
                return room.seed();
            }
        }
        return rooms.isEmpty() ? fallback : rooms.get(0).seed();
    }

    private static List<Long> collectStorageBlocks(ServerLevel level, Set<Long> blocks) {
        List<Long> storage = new ArrayList<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (long key : blocks) {
            cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
            if (level.hasChunkAt(cursor) && isStorageBlock(level.getBlockState(cursor))) {
                storage.add(key);
            }
        }
        return storage;
    }

    private static LongOpenHashSet blocksOfOtherStructure(RegionRecord fishery, RoomLabel label) {
        LongOpenHashSet other = new LongOpenHashSet();
        for (RegionRecord.RoomRecord room : fishery.rooms()) {
            if (room.isWaters() || room.hasLabel(label)) {
                continue;
            }
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                other.add(it.nextLong());
            }
        }
        return other;
    }

    private static LongOpenHashSet collectBlockSet(List<RegionRecord.RoomRecord> rooms) {
        LongOpenHashSet set = new LongOpenHashSet();
        for (RegionRecord.RoomRecord room : rooms) {
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                set.add(it.nextLong());
            }
        }
        return set;
    }

    private static Set<Long> unionRoomBlocks(List<RegionRecord.RoomRecord> rooms) {
        Set<Long> all = new HashSet<>();
        for (RegionRecord.RoomRecord room : rooms) {
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                all.add(it.nextLong());
            }
        }
        return all;
    }

    private static boolean sharesAnyBlock(LongSet a, Set<Long> b) {
        LongIterator it = a.iterator();
        while (it.hasNext()) {
            if (b.contains(it.nextLong())) {
                return true;
            }
        }
        return false;
    }

    private static boolean sharesOrTouches(Set<Long> a, Set<Long> b) {
        for (long key : a) {
            if (b.contains(key)) {
                return true;
            }
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            for (int i = 0; i < 6; i++) {
                if (b.contains(BlockKeys.pack(x + DX[i], y + DY[i], z + DZ[i]))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean touchesWithinOne(LongSet dockBlocks, LongSet watersBlocks) {
        LongIterator it = dockBlocks.iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            for (int i = 0; i < 6; i++) {
                if (watersBlocks.contains(BlockKeys.pack(x + DX[i], y + DY[i], z + DZ[i]))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static long lowestKey(Set<Long> blocks) {
        long best = Long.MAX_VALUE;
        for (long key : blocks) {
            if (key < best) {
                best = key;
            }
        }
        return best == Long.MAX_VALUE ? 0L : best;
    }

    private FisheryRegionScanner() {
    }
}
