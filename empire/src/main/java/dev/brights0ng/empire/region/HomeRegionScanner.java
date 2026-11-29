// Written by Gemini.
package dev.brights0ng.empire.region;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import javax.annotation.Nullable;

import dev.brights0ng.empire.Empire;
import dev.brights0ng.empire.civilian.CivilianBeds;
import dev.brights0ng.empire.data.EmpireRecord;
import dev.brights0ng.empire.data.EmpireSavedData;
import dev.brights0ng.empire.data.RegionRecord;
import dev.brights0ng.empire.rules.BlockKeys;
import dev.brights0ng.empire.rules.ChunkKeys;
import dev.brights0ng.empire.rules.RegionFloodFill;
import dev.brights0ng.empire.rules.RegionInvalidReason;
import dev.brights0ng.empire.rules.RegionOrigin;
import dev.brights0ng.empire.rules.RegionRooms;
import dev.brights0ng.empire.rules.RegionRules;
import dev.brights0ng.empire.rules.RegionType;
import dev.brights0ng.empire.rules.RoomLabel;
import dev.brights0ng.empire.rules.RoomSeparator;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Flood-fill scanner, room manager, and validator for {@link RegionType#HOME} regions (D4, D5; updated 2026-11-28).
 *
 * <p>Indoor-region single-room model (Bright, 2026-11-28): initial {@code HOME} creation only generates the single room
 * containing the seed bed (stopping at door separators). Additional rooms beyond a door separator are added explicitly
 * by clicking a block in the adjoining room while holding the Administrative Ledger with the {@code HOME} selected.
 * Rooms of a {@code HOME} remain connected via door separators ({@link RoomSeparator#DOOR}).
 */
public final class HomeRegionScanner {

    /** Whitelisted interior blocks for {@code HOME} flood fill ({@code empire:region_home_interior}). */
    public static final TagKey<Block> INTERIOR_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_home_interior"));

    /** Hazard blocks that abort {@code HOME} flood fill and invalidate existing homes ({@code empire:region_home_hazards}). */
    public static final TagKey<Block> HAZARDS_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_home_hazards"));

    /** Minimum block light required on spawnable floor spots (provisional default, D5). */
    public static final int MIN_BLOCK_LIGHT = 1;
    /** Room separator categories for {@link RegionType#HOME}: doors only (Bright, 2026-11-28). */
    public static final Set<RoomSeparator> HOME_SEPARATORS = EnumSet.of(RoomSeparator.DOOR);

    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};

    public record ScanResult(@Nullable RegionRecord region, RegionInvalidReason failure) {

        public boolean succeeded() {
            return region != null && failure == RegionInvalidReason.NONE;
        }
    }

    public record AddRoomResult(@Nullable RegionRecord.RoomRecord room, RegionInvalidReason failure) {

        public boolean succeeded() {
            return room != null && failure == RegionInvalidReason.NONE;
        }
    }

    public record RescanResult(Set<Long> blocks, List<RegionRecord.RoomRecord> rooms, Set<Long> separators,
                               long seed, RegionInvalidReason failure) {

        public boolean succeeded() {
            return failure == RegionInvalidReason.NONE && !blocks.isEmpty() && !rooms.isEmpty();
        }
    }

    public enum RemoveOutcome {
        NONE,
        REMOVED_ROOM,
        DELETED_REGION
    }

    /** True if {@code state} is a {@code HOME} room separator (doors only). */
    public static boolean isSeparator(BlockState state) {
        return RegionRoomScanner.isSeparator(state, HOME_SEPARATORS);
    }

    /**
     * Resolves an interior starting cell for adding a room to a selected {@code HOME}: uses {@code clickedPos} if it
     * is a non-separator whitelisted interior block, otherwise tries {@code clickedPos.relative(face)} (so clicking a
     * floor or wall inside the room beyond a door resolves to that room's air).
     */
    @Nullable
    public static BlockPos resolveRoomClickSeed(BlockGetter level, BlockPos clickedPos, @Nullable Direction face) {
        BlockState state = level.getBlockState(clickedPos);
        if (isSeparator(state)) {
            return null;
        }
        if (isInterior(level, clickedPos, state)) {
            return clickedPos.immutable();
        }
        if (face != null) {
            BlockPos adj = clickedPos.relative(face);
            BlockState adjState = level.getBlockState(adj);
            if (!isSeparator(adjState) && isInterior(level, adj, adjState)) {
                return adj.immutable();
            }
        }
        return null;
    }

    /**
     * Flood-fills a single adjoining room beyond a door separator and adds it to {@code home} (Bright, 2026-11-28).
     * The new room must be connected to at least one existing room of {@code home} through a door separator.
     */
    public static AddRoomResult addRoom(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                        RegionRecord home, BlockPos clickedPos, @Nullable Direction face) {
        BlockPos seedPos = resolveRoomClickSeed(level, clickedPos, face);
        if (seedPos == null) {
            return new AddRoomResult(null, RegionInvalidReason.TOO_SMALL);
        }
        if (!level.hasChunkAt(seedPos)) {
            return new AddRoomResult(null, RegionInvalidReason.UNSTAKED);
        }
        long chunk = ChunkKeys.pack(seedPos.getX() >> 4, seedPos.getZ() >> 4);
        if (!empire.state().staked().contains(chunk)) {
            return new AddRoomResult(null, RegionInvalidReason.UNSTAKED);
        }
        if (isExposedToSky(level, seedPos.getX(), seedPos.getY(), seedPos.getZ())) {
            return new AddRoomResult(null, RegionInvalidReason.EXPOSED_TO_SKY);
        }
        RegionRecord existingAtSeed = data.regionAt(seedPos);
        if (existingAtSeed != null) {
            return new AddRoomResult(null, RegionInvalidReason.OVERLAPS_EXISTING);
        }

        LongOpenHashSet existingRoomBlocks = collectAllRoomBlocks(home.rooms());
        int budget = Math.max(1, RegionRules.HOME_MAX_BLOCKS - home.blockCount());
        RegionFloodFill.Result fill = floodFillSingleRoom(
                level, data, empire,
                seedPos.getX(), seedPos.getY(), seedPos.getZ(),
                home.id(), existingRoomBlocks, budget);
        if (!fill.succeeded()) {
            return new AddRoomResult(null, fill.failure());
        }

        Set<Long> newBlocks = fill.blocks();
        // Verify the new room connects to an existing room of this HOME via at least one door separator.
        Set<Long> bridgeDoors = findSeparatorsBetween(level, data, empire, home.id(), newBlocks, existingRoomBlocks);
        if (bridgeDoors.isEmpty()) {
            return new AddRoomResult(null, RegionInvalidReason.NOT_CONNECTED);
        }

        boolean outdoor = isRoomOutdoor(level, newBlocks);
        Set<RoomLabel> labels = EnumSet.of(outdoor ? RoomLabel.OUTDOOR : RoomLabel.INDOOR);
        long roomSeed = pickRoomSeed(level, newBlocks, seedPos.asLong());

        List<RegionRecord.RoomRecord> updatedRooms = new ArrayList<>(home.rooms().size() + 1);
        for (RegionRecord.RoomRecord r : home.rooms()) {
            updatedRooms.add(new RegionRecord.RoomRecord(
                    updatedRooms.size(), r.seed(), r.blocks(), r.labels(), r.storageBlocks()));
        }
        RegionRecord.RoomRecord addedRoom = new RegionRecord.RoomRecord(
                updatedRooms.size(), roomSeed, newBlocks, labels, List.of());
        updatedRooms.add(addedRoom);

        Set<Long> allSeparators = collectConnectingSeparators(level, data, empire, home.id(), updatedRooms);
        Set<Long> allBlocks = unionRoomsAndSeparators(updatedRooms, allSeparators);

        if (allBlocks.size() > RegionRules.HOME_MAX_BLOCKS) {
            return new AddRoomResult(null, RegionInvalidReason.TOO_LARGE);
        }
        // Check hazards inside/adjacent to the new room and monster-safe light if the added room is indoor.
        RegionInvalidReason roomCheck = validateSingleRoomAddition(level, newBlocks, outdoor);
        if (roomCheck != RegionInvalidReason.NONE) {
            return new AddRoomResult(null, roomCheck);
        }

        data.replaceRegionBlocks(home, allBlocks);
        home.setRoomRecords(updatedRooms, allSeparators);
        home.setSeed(resolveSeed(level, home));
        home.bumpRevision();
        data.setDirty();

        RegionManager.updateRegion(level, data, home, level.getGameTime());
        return new AddRoomResult(home.roomAt(seedPos), RegionInvalidReason.NONE);
    }

    /**
     * Removes the room containing {@code pos} from {@code home}, deleting {@code home} if no rooms (or no kept indoor
     * rooms connected to remaining rooms) remain.
     */
    public static RemoveOutcome removeRoomAt(ServerLevel level, EmpireSavedData data, RegionRecord home,
                                             BlockPos pos, long gameTime) {
        if (home.rooms().isEmpty()) {
            if (!home.containsBlock(pos)) {
                return RemoveOutcome.NONE;
            }
            RegionManager.detachAllInhabitants(level, data, home);
            data.removeRegion(home.id());
            return RemoveOutcome.DELETED_REGION;
        }
        RegionRecord.RoomRecord target = home.roomAt(pos);
        if (target == null) {
            return RemoveOutcome.NONE;
        }

        List<RegionRecord.RoomRecord> candidates = new ArrayList<>();
        boolean hasKeptIndoor = false;
        for (RegionRecord.RoomRecord room : home.rooms()) {
            if (room != target) {
                candidates.add(room);
                if (!room.isOutdoor()) {
                    hasKeptIndoor = true;
                }
            }
        }

        LongOpenHashSet keptSeparators = new LongOpenHashSet();
        LongIterator sepIt = home.separators().iterator();
        while (sepIt.hasNext()) {
            long sep = sepIt.nextLong();
            if (!isAdjacentToBlockSet(sep, target.blocks())) {
                keptSeparators.add(sep);
            }
        }

        // Keep rooms still connected to a kept indoor room (dropping orphaned porches or cut-off annexes).
        List<RegionRecord.RoomRecord> remaining = new ArrayList<>();
        if (hasKeptIndoor) {
            int anchorIdx = pickPrimaryRoomIndex(level, candidates, home.seed());
            boolean[] reachable = new boolean[candidates.size()];
            Deque<Integer> queue = new ArrayDeque<>();
            if (anchorIdx >= 0) {
                reachable[anchorIdx] = true;
                queue.add(anchorIdx);
            }
            while (!queue.isEmpty()) {
                RegionRecord.RoomRecord cur = candidates.get(queue.poll());
                LongIterator sIt = keptSeparators.iterator();
                while (sIt.hasNext()) {
                    long sep = sIt.nextLong();
                    if (!isAdjacentToBlockSet(sep, cur.blocks())) {
                        continue;
                    }
                    for (int j = 0; j < candidates.size(); j++) {
                        if (!reachable[j] && isAdjacentToBlockSet(sep, candidates.get(j).blocks())) {
                            reachable[j] = true;
                            queue.add(j);
                        }
                    }
                }
            }
            for (int i = 0; i < candidates.size(); i++) {
                if (reachable[i]) {
                    remaining.add(candidates.get(i));
                }
            }
        } else if (target.isOutdoor()) {
            remaining.addAll(candidates);
        }

        if (remaining.isEmpty()) {
            RegionManager.detachAllInhabitants(level, data, home);
            data.removeRegion(home.id());
            return RemoveOutcome.DELETED_REGION;
        }

        // Keep only separators still bridging at least two kept rooms.
        List<Long> finalSeparators = new ArrayList<>();
        LongIterator ksIt = keptSeparators.iterator();
        while (ksIt.hasNext()) {
            long sep = ksIt.nextLong();
            int adjRooms = 0;
            for (RegionRecord.RoomRecord room : remaining) {
                if (isAdjacentToBlockSet(sep, room.blocks())) {
                    adjRooms++;
                    if (adjRooms >= 2) {
                        finalSeparators.add(sep);
                        break;
                    }
                }
            }
        }

        Set<Long> allBlocks = new HashSet<>();
        for (RegionRecord.RoomRecord room : remaining) {
            LongIterator bit = room.blocks().iterator();
            while (bit.hasNext()) {
                allBlocks.add(bit.nextLong());
            }
        }
        allBlocks.addAll(finalSeparators);

        data.replaceRegionBlocks(home, allBlocks);
        home.setRoomRecords(remaining, finalSeparators);
        home.setSeed(resolveSeed(level, home));
        home.bumpRevision();
        data.setDirty();

        RegionManager.updateRegion(level, data, home, gameTime);
        return RemoveOutcome.REMOVED_ROOM;
    }

    private static int pickPrimaryRoomIndex(ServerLevel level, List<RegionRecord.RoomRecord> rooms, long homeSeed) {
        for (int i = 0; i < rooms.size(); i++) {
            RegionRecord.RoomRecord r = rooms.get(i);
            if (!r.isOutdoor() && r.blocks().contains(homeSeed)) {
                return i;
            }
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int i = 0; i < rooms.size(); i++) {
            RegionRecord.RoomRecord r = rooms.get(i);
            if (r.isOutdoor()) {
                continue;
            }
            LongIterator it = r.blocks().iterator();
            while (it.hasNext()) {
                long k = it.nextLong();
                cursor.set(BlockKeys.getX(k), BlockKeys.getY(k), BlockKeys.getZ(k));
                if (level.hasChunkAt(cursor) && CivilianBeds.isBedHead(level.getBlockState(cursor))) {
                    return i;
                }
            }
        }
        for (int i = 0; i < rooms.size(); i++) {
            if (!rooms.get(i).isOutdoor()) {
                return i;
            }
        }
        return rooms.isEmpty() ? -1 : 0;
    }

    private static boolean isAdjacentToBlockSet(long packedPos, LongSet set) {
        int x = BlockKeys.getX(packedPos);
        int y = BlockKeys.getY(packedPos);
        int z = BlockKeys.getZ(packedPos);
        for (int i = 0; i < 6; i++) {
            if (set.contains(BlockKeys.pack(x + DX[i], y + DY[i], z + DZ[i]))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAdjacentToSet(long packedPos, Set<Long> set) {
        int x = BlockKeys.getX(packedPos);
        int y = BlockKeys.getY(packedPos);
        int z = BlockKeys.getZ(packedPos);
        for (int i = 0; i < 6; i++) {
            if (set.contains(BlockKeys.pack(x + DX[i], y + DY[i], z + DZ[i]))) {
                return true;
            }
        }
        return false;
    }

    /** Partitions a {@code HOME} block set into door-separated rooms labelled {@code INDOOR} or {@code OUTDOOR}. */
    public static RegionRooms.Partition partitionRooms(ServerLevel level, Set<Long> regionBlocks) {
        return RegionRoomScanner.partition(
                level, regionBlocks, HOME_SEPARATORS, true, (pos, state) -> isInterior(level, pos, state));
    }

    /**
     * True if {@code state} at {@code pos} is whitelisted as {@code HOME} interior: air, blocks in
     * {@code empire:region_home_interior} (including {@code #minecraft:climbable}), or any non-fluid block without
     * collision.
     */
    public static boolean isInterior(BlockGetter level, BlockPos pos, BlockState state) {
        if (state.isAir() || state.is(INTERIOR_TAG) || state.is(BlockTags.CLIMBABLE)) {
            return true;
        }
        return state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty();
    }

    public static boolean isHazard(BlockState state) {
        return state.is(HAZARDS_TAG);
    }

    /**
     * True if {@code (x, y, z)} has direct sky exposure (no motion-blocking block such as stone or glass above it).
     * Uses the synchronous {@link Heightmap.Types#MOTION_BLOCKING} heightmap so glass roofs/windows are allowed and
     * roof breaks invalidate immediately (D5).
     */
    public static boolean isExposedToSky(ServerLevel level, int x, int y, int z) {
        return y + 1 >= level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
    }

    /** True if every chunk touched by {@code region} is currently loaded in {@code level}. */
    public static boolean areChunksLoaded(ServerLevel level, RegionRecord region) {
        LongIterator it = region.chunks().iterator();
        while (it.hasNext()) {
            long chunk = it.nextLong();
            if (!level.hasChunk(ChunkKeys.getX(chunk), ChunkKeys.getZ(chunk))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Flood-fills a candidate single-room {@link RegionType#HOME} starting at {@code start} (stopping at door
     * separators) and validates it against all D5 rules. Does not register the resulting region in {@code data}.
     */
    public static ScanResult scan(ServerLevel level, EmpireSavedData data, EmpireRecord empire, BlockPos start,
                                  RegionOrigin origin) {
        RegionFloodFill.Result fill = floodFillSingleRoom(
                level, data, empire, start.getX(), start.getY(), start.getZ(),
                null, LongSets.EMPTY_SET, RegionRules.HOME_MAX_BLOCKS);

        if (!fill.succeeded()) {
            return new ScanResult(null, fill.failure());
        }

        boolean outdoor = isRoomOutdoor(level, fill.blocks());
        Set<RoomLabel> labels = EnumSet.of(outdoor ? RoomLabel.OUTDOOR : RoomLabel.INDOOR);
        long roomSeed = pickRoomSeed(level, fill.blocks(), start.asLong());
        RegionRecord.RoomRecord singleRoom = new RegionRecord.RoomRecord(
                0, roomSeed, fill.blocks(), labels, List.of());

        RegionRecord candidate = new RegionRecord(
                UUID.randomUUID(), empire.id(), RegionType.HOME, origin, roomSeed, fill.blocks());
        candidate.setRoomRecords(List.of(singleRoom), Set.of());
        RegionInvalidReason reason = validatePartitioned(level, data, empire, candidate);
        if (reason != RegionInvalidReason.NONE) {
            return new ScanResult(null, reason);
        }
        return new ScanResult(candidate, RegionInvalidReason.NONE);
    }

    /**
     * Re-flood-fills an existing {@code AUTO} {@link RegionType#HOME} per room (each room stopping at door separators;
     * merging rooms whose separating wall/door was knocked down), recomputes shared connecting doors, and validates
     * against all D5 rules.
     */
    public static RescanResult rescan(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                      RegionRecord region) {
        List<RegionRecord.RoomRecord> oldRooms = region.rooms();
        if (oldRooms.isEmpty()) {
            // Legacy single-block-set save fallback: rescan from region.seed().
            long seed = resolveSeed(level, region);
            if (!empire.state().staked().contains(BlockKeys.chunkKey(seed))) {
                return new RescanResult(Set.of(), List.of(), Set.of(), seed, RegionInvalidReason.UNSTAKED);
            }
            RegionFloodFill.Result fill = floodFillSingleRoom(
                    level, data, empire, BlockKeys.getX(seed), BlockKeys.getY(seed), BlockKeys.getZ(seed),
                    region.id(), LongSets.EMPTY_SET, RegionRules.HOME_MAX_BLOCKS);
            if (!fill.succeeded()) {
                return new RescanResult(Set.of(), List.of(), Set.of(), seed, fill.failure());
            }
            boolean outdoor = isRoomOutdoor(level, fill.blocks());
            RegionRecord.RoomRecord room = new RegionRecord.RoomRecord(
                    0, seed, fill.blocks(), EnumSet.of(outdoor ? RoomLabel.OUTDOOR : RoomLabel.INDOOR), List.of());
            RegionRecord candidate = new RegionRecord(
                    region.id(), region.empireId(), region.type(), region.origin(), seed, fill.blocks());
            candidate.setRoomRecords(List.of(room), Set.of());
            RegionInvalidReason reason = validatePartitioned(level, data, empire, candidate);
            if (reason != RegionInvalidReason.NONE) {
                return new RescanResult(Set.of(), List.of(room), Set.of(), seed, reason);
            }
            return new RescanResult(fill.blocks(), List.of(room), Set.of(), seed, RegionInvalidReason.NONE);
        }

        // Rescan each existing room from its own seed (stopping at door separators).
        // If two rooms merged (wall/door removed), deduplicate via covered blocks.
        List<RegionRecord.RoomRecord> rescannedRooms = new ArrayList<>(oldRooms.size());
        LongOpenHashSet coveredBlocks = new LongOpenHashSet();
        for (RegionRecord.RoomRecord oldRoom : oldRooms) {
            long roomSeed = resolveSingleRoomSeed(level, oldRoom);
            if (roomSeed == Long.MIN_VALUE || coveredBlocks.contains(roomSeed)) {
                continue;
            }
            if (!empire.state().staked().contains(BlockKeys.chunkKey(roomSeed))) {
                return new RescanResult(Set.of(), List.of(), Set.of(), region.seed(), RegionInvalidReason.UNSTAKED);
            }
            RegionFloodFill.Result fill = floodFillSingleRoom(
                    level, data, empire,
                    BlockKeys.getX(roomSeed), BlockKeys.getY(roomSeed), BlockKeys.getZ(roomSeed),
                    region.id(), LongSets.EMPTY_SET, RegionRules.HOME_MAX_BLOCKS);
            if (!fill.succeeded()) {
                return new RescanResult(Set.of(), List.of(), Set.of(), region.seed(), fill.failure());
            }
            Set<Long> blocks = fill.blocks();
            // If this fill overlaps an already-rescanned room (wall/door knocked down), skip duplicate.
            if (sharesAnyBlock(coveredBlocks, blocks)) {
                continue;
            }
            for (long key : blocks) {
                coveredBlocks.add(key);
            }
            boolean outdoor = isRoomOutdoor(level, blocks);
            Set<RoomLabel> labels = EnumSet.of(outdoor ? RoomLabel.OUTDOOR : RoomLabel.INDOOR);
            long updatedSeed = pickRoomSeed(level, blocks, roomSeed);
            rescannedRooms.add(new RegionRecord.RoomRecord(
                    rescannedRooms.size(), updatedSeed, blocks, labels, List.of()));
        }

        if (rescannedRooms.isEmpty()) {
            return new RescanResult(Set.of(), List.of(), Set.of(), region.seed(), RegionInvalidReason.TOO_SMALL);
        }

        // Recompute door separators bridging rooms; keep only the connected component anchored at the primary room
        // (so walling off a doorway cleanly detaches the walled-off room).
        Set<Long> separators = collectConnectingSeparators(level, data, empire, region.id(), rescannedRooms);
        List<RegionRecord.RoomRecord> connected = filterConnectedRooms(level, rescannedRooms, separators, region.seed());
        if (connected.size() != rescannedRooms.size()) {
            separators = collectConnectingSeparators(level, data, empire, region.id(), connected);
        }

        List<RegionRecord.RoomRecord> indexed = new ArrayList<>(connected.size());
        for (RegionRecord.RoomRecord r : connected) {
            indexed.add(new RegionRecord.RoomRecord(
                    indexed.size(), r.seed(), r.blocks(), r.labels(), r.storageBlocks()));
        }
        Set<Long> allBlocks = unionRoomsAndSeparators(indexed, separators);
        RegionRecord candidate = new RegionRecord(
                region.id(), region.empireId(), region.type(), region.origin(), region.seed(), allBlocks);
        candidate.setRoomRecords(indexed, separators);
        long resolvedSeed = resolveSeed(level, candidate);
        candidate.setSeed(resolvedSeed);

        RegionInvalidReason reason = validatePartitioned(level, data, empire, candidate);
        if (reason != RegionInvalidReason.NONE) {
            return new RescanResult(Set.of(), indexed, separators, resolvedSeed, reason);
        }
        return new RescanResult(allBlocks, indexed, separators, resolvedSeed, RegionInvalidReason.NONE);
    }

    private static List<RegionRecord.RoomRecord> filterConnectedRooms(ServerLevel level,
                                                                      List<RegionRecord.RoomRecord> rooms,
                                                                      Set<Long> separators,
                                                                      long homeSeed) {
        if (rooms.size() <= 1) {
            return rooms;
        }
        int anchor = pickPrimaryRoomIndex(level, rooms, homeSeed);
        if (anchor < 0) {
            return rooms;
        }
        boolean[] visited = new boolean[rooms.size()];
        Deque<Integer> queue = new ArrayDeque<>();
        visited[anchor] = true;
        queue.add(anchor);
        while (!queue.isEmpty()) {
            RegionRecord.RoomRecord cur = rooms.get(queue.poll());
            for (long sep : separators) {
                if (!isAdjacentToBlockSet(sep, cur.blocks())) {
                    continue;
                }
                for (int j = 0; j < rooms.size(); j++) {
                    if (!visited[j] && isAdjacentToBlockSet(sep, rooms.get(j).blocks())) {
                        visited[j] = true;
                        queue.add(j);
                    }
                }
            }
        }
        List<RegionRecord.RoomRecord> out = new ArrayList<>(rooms.size());
        for (int i = 0; i < rooms.size(); i++) {
            if (visited[i]) {
                out.add(rooms.get(i));
            }
        }
        return out;
    }

    /**
     * Resolves the flood-fill seed for {@code region}: keeps {@code region.seed()} if it is still an indoor bed head,
     * otherwise migrates to another indoor bed head (or any bed head as fallback) already in {@code region.blocks()}
     * (lowest packed coordinate for determinism), or keeps {@code region.seed()} fixed if no bed exists.
     */
    public static long resolveSeed(ServerLevel level, RegionRecord region) {
        long currentSeed = region.seed();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(
                BlockKeys.getX(currentSeed), BlockKeys.getY(currentSeed), BlockKeys.getZ(currentSeed));
        if (level.hasChunkAt(cursor) && CivilianBeds.isBedHead(level.getBlockState(cursor))
                && region.isIndoorBlock(currentSeed)) {
            return currentSeed;
        }
        long indoorMigrated = Long.MAX_VALUE;
        boolean foundIndoor = false;
        long anyMigrated = Long.MAX_VALUE;
        boolean foundAny = false;
        LongIterator it = region.blocks().iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
            if (level.hasChunkAt(cursor) && CivilianBeds.isBedHead(level.getBlockState(cursor))) {
                if (region.isIndoorBlock(key)) {
                    if (!foundIndoor || key < indoorMigrated) {
                        indoorMigrated = key;
                        foundIndoor = true;
                    }
                }
                if (!foundAny || key < anyMigrated) {
                    anyMigrated = key;
                    foundAny = true;
                }
            }
        }
        if (foundIndoor) {
            return indoorMigrated;
        }
        return foundAny ? anyMigrated : currentSeed;
    }

    private static long resolveSingleRoomSeed(ServerLevel level, RegionRecord.RoomRecord room) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        long current = room.seed();
        cursor.set(BlockKeys.getX(current), BlockKeys.getY(current), BlockKeys.getZ(current));
        if (level.hasChunkAt(cursor)) {
            BlockState st = level.getBlockState(cursor);
            if (!isSeparator(st) && isInterior(level, cursor, st)
                    && !isExposedToSky(level, cursor.getX(), cursor.getY(), cursor.getZ())) {
                if (CivilianBeds.isBedHead(st)) {
                    return current;
                }
            }
        }
        long bestBed = Long.MAX_VALUE;
        boolean foundBed = false;
        long bestAny = Long.MAX_VALUE;
        boolean foundAny = false;
        LongIterator it = room.blocks().iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            cursor.set(x, y, z);
            if (!level.hasChunkAt(cursor)) {
                continue;
            }
            BlockState st = level.getBlockState(cursor);
            if (isSeparator(st) || !isInterior(level, cursor, st) || isExposedToSky(level, x, y, z)) {
                continue;
            }
            if (CivilianBeds.isBedHead(st)) {
                if (!foundBed || key < bestBed) {
                    bestBed = key;
                    foundBed = true;
                }
            }
            if (!foundAny || key < bestAny) {
                bestAny = key;
                foundAny = true;
            }
        }
        if (foundBed) {
            return bestBed;
        }
        // Keep current seed if still valid non-separator interior; else migrate to best interior cell.
        cursor.set(BlockKeys.getX(current), BlockKeys.getY(current), BlockKeys.getZ(current));
        if (level.hasChunkAt(cursor)) {
            BlockState st = level.getBlockState(cursor);
            if (!isSeparator(st) && isInterior(level, cursor, st)
                    && !isExposedToSky(level, cursor.getX(), cursor.getY(), cursor.getZ())) {
                return current;
            }
        }
        return foundAny ? bestAny : Long.MIN_VALUE;
    }

    private static long pickRoomSeed(ServerLevel level, Set<Long> roomBlocks, long preferred) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        if (roomBlocks.contains(preferred)) {
            cursor.set(BlockKeys.getX(preferred), BlockKeys.getY(preferred), BlockKeys.getZ(preferred));
            if (level.hasChunkAt(cursor) && CivilianBeds.isBedHead(level.getBlockState(cursor))) {
                return preferred;
            }
        }
        long bestBed = Long.MAX_VALUE;
        boolean foundBed = false;
        for (long key : roomBlocks) {
            cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
            if (level.hasChunkAt(cursor) && CivilianBeds.isBedHead(level.getBlockState(cursor))) {
                if (!foundBed || key < bestBed) {
                    bestBed = key;
                    foundBed = true;
                }
            }
        }
        if (foundBed) {
            return bestBed;
        }
        return roomBlocks.contains(preferred) ? preferred : (roomBlocks.isEmpty() ? preferred : roomBlocks.iterator().next());
    }

    private static RegionFloodFill.Result floodFillSingleRoom(ServerLevel level, EmpireSavedData data,
                                                              EmpireRecord empire,
                                                              int startX, int startY, int startZ,
                                                              @Nullable UUID ignoreRegionId,
                                                              LongSet otherRoomBoundary,
                                                              int maxBlocks) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        return RegionFloodFill.fill(
                startX, startY, startZ,
                maxBlocks,
                (x, y, z) -> {
                    cursor.set(x, y, z);
                    if (!level.hasChunkAt(cursor)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    BlockState state = level.getBlockState(cursor);
                    if (isHazard(state)) {
                        return RegionFloodFill.Cell.HAZARD;
                    }
                    if (isSeparator(state)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    long chunk = ChunkKeys.pack(x >> 4, z >> 4);
                    if (!empire.state().staked().contains(chunk)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    long key = BlockKeys.pack(x, y, z);
                    if (otherRoomBoundary.contains(key)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    RegionRecord existing = data.regionAt(key);
                    if (existing != null && !existing.id().equals(ignoreRegionId)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    if (isExposedToSky(level, x, y, z)) {
                        return RegionFloodFill.Cell.BOUNDARY;
                    }
                    return isInterior(level, cursor, state)
                            ? RegionFloodFill.Cell.INCLUDE
                            : RegionFloodFill.Cell.BOUNDARY;
                });
    }

    /** True if any cell in {@code roomBlocks} touches a non-separator whitelisted interior block exposed to open sky. */
    private static boolean isRoomOutdoor(ServerLevel level, Set<Long> roomBlocks) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (long key : roomBlocks) {
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            if (isExposedToSky(level, x, y, z)) {
                return true;
            }
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                long nKey = BlockKeys.pack(nx, ny, nz);
                if (roomBlocks.contains(nKey)) {
                    continue;
                }
                cursor.set(nx, ny, nz);
                if (!level.hasChunkAt(cursor) || !isExposedToSky(level, nx, ny, nz)) {
                    continue;
                }
                BlockState state = level.getBlockState(cursor);
                if (!isSeparator(state) && isInterior(level, cursor, state)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<Long> findSeparatorsBetween(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                                   UUID regionId, Set<Long> newRoom, LongSet existingRooms) {
        Set<Long> found = new HashSet<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (long key : newRoom) {
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                long nKey = BlockKeys.pack(nx, ny, nz);
                if (newRoom.contains(nKey) || existingRooms.contains(nKey) || found.contains(nKey)) {
                    continue;
                }
                if (!empire.state().staked().contains(ChunkKeys.pack(nx >> 4, nz >> 4))) {
                    continue;
                }
                RegionRecord owner = data.regionAt(nKey);
                if (owner != null && !owner.id().equals(regionId)) {
                    continue;
                }
                cursor.set(nx, ny, nz);
                if (level.hasChunkAt(cursor)
                        && isSeparator(level.getBlockState(cursor))
                        && isAdjacentToBlockSet(nKey, existingRooms)) {
                    found.add(nKey);
                }
            }
        }
        return found;
    }

    private static Set<Long> collectConnectingSeparators(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                                         UUID regionId, List<RegionRecord.RoomRecord> rooms) {
        if (rooms.size() < 2) {
            return Set.of();
        }
        Set<Long> separators = new HashSet<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int i = 0; i < rooms.size(); i++) {
            LongIterator it = rooms.get(i).blocks().iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                int x = BlockKeys.getX(key);
                int y = BlockKeys.getY(key);
                int z = BlockKeys.getZ(key);
                for (int d = 0; d < 6; d++) {
                    int nx = x + DX[d];
                    int ny = y + DY[d];
                    int nz = z + DZ[d];
                    long nKey = BlockKeys.pack(nx, ny, nz);
                    if (separators.contains(nKey)) {
                        continue;
                    }
                    if (!empire.state().staked().contains(ChunkKeys.pack(nx >> 4, nz >> 4))) {
                        continue;
                    }
                    RegionRecord owner = data.regionAt(nKey);
                    if (owner != null && !owner.id().equals(regionId)) {
                        continue;
                    }
                    cursor.set(nx, ny, nz);
                    if (!level.hasChunkAt(cursor) || !isSeparator(level.getBlockState(cursor))) {
                        continue;
                    }
                    for (int j = i + 1; j < rooms.size(); j++) {
                        if (isAdjacentToBlockSet(nKey, rooms.get(j).blocks())) {
                            separators.add(nKey);
                            break;
                        }
                    }
                }
            }
        }
        return separators;
    }

    private static RegionInvalidReason validateSingleRoomAddition(ServerLevel level, Set<Long> blocks, boolean outdoor) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        for (long key : blocks) {
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            cursor.set(x, y, z);
            BlockState state = level.getBlockState(cursor);
            if (isHazard(state)) {
                return RegionInvalidReason.HAZARD;
            }
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                if (blocks.contains(BlockKeys.pack(nx, ny, nz))) {
                    continue;
                }
                neighbor.set(nx, ny, nz);
                if (level.hasChunkAt(neighbor) && isHazard(level.getBlockState(neighbor))) {
                    return RegionInvalidReason.HAZARD;
                }
            }
            if (!outdoor
                    && state.getCollisionShape(level, cursor).isEmpty()
                    && !state.is(BlockTags.WOOL_CARPETS)
                    && !blocks.contains(BlockKeys.pack(x, y - 1, z))) {
                below.set(x, y - 1, z);
                BlockState belowState = level.getBlockState(below);
                if (belowState.isFaceSturdy(level, below, Direction.UP)
                        && level.getBrightness(LightLayer.BLOCK, cursor) < MIN_BLOCK_LIGHT) {
                    return RegionInvalidReason.TOO_DARK;
                }
            }
        }
        return RegionInvalidReason.NONE;
    }

    private static LongOpenHashSet collectAllRoomBlocks(List<RegionRecord.RoomRecord> rooms) {
        LongOpenHashSet set = new LongOpenHashSet();
        for (RegionRecord.RoomRecord r : rooms) {
            LongIterator it = r.blocks().iterator();
            while (it.hasNext()) {
                set.add(it.nextLong());
            }
        }
        return set;
    }

    private static Set<Long> unionRoomsAndSeparators(List<RegionRecord.RoomRecord> rooms, Set<Long> separators) {
        Set<Long> all = new HashSet<>(separators);
        for (RegionRecord.RoomRecord r : rooms) {
            LongIterator it = r.blocks().iterator();
            while (it.hasNext()) {
                all.add(it.nextLong());
            }
        }
        return all;
    }

    private static boolean sharesAnyBlock(LongSet a, Set<Long> b) {
        for (long key : b) {
            if (a.contains(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Re-partitions {@code region}'s current fixed block set into rooms and updates {@code region}.
     * Returns true if the room partition or labels changed.
     */
    public static boolean refreshRooms(ServerLevel level, RegionRecord region) {
        Set<Long> blockSet = new HashSet<>(Math.max(16, (int) (region.blockCount() / 0.75f) + 1));
        LongIterator it = region.blocks().iterator();
        while (it.hasNext()) {
            blockSet.add(it.nextLong());
        }
        return region.setRooms(partitionRooms(level, blockSet));
    }

    /**
     * Refreshes {@code region}'s rooms and validates it against all D5 + room rules:
     * total cap, effective indoor volume, height, territory, disjointness, sky exposure, indoor block light,
     * hazards (inside or 6-adjacent), and indoor bed presence.
     */
    public static RegionInvalidReason validate(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                               RegionRecord region) {
        refreshRooms(level, region);
        return validatePartitioned(level, data, empire, region);
    }

    private static RegionInvalidReason validatePartitioned(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                                           RegionRecord region) {
        int totalCount = region.blockCount();
        if (totalCount > RegionRules.HOME_MAX_BLOCKS) {
            return RegionInvalidReason.TOO_LARGE;
        }
        int effectiveCount = region.effectiveVolume();
        if (effectiveCount < RegionRules.HOME_MIN_BLOCKS) {
            return RegionInvalidReason.TOO_SMALL;
        }
        if (region.maxY() - region.minY() + 1 < RegionRules.HOME_MIN_HEIGHT) {
            return RegionInvalidReason.TOO_SHORT;
        }

        // Territory check: all touched chunks must remain staked by this empire.
        LongIterator chunkIt = region.chunks().iterator();
        while (chunkIt.hasNext()) {
            if (!empire.state().staked().contains(chunkIt.nextLong())) {
                return RegionInvalidReason.UNSTAKED;
            }
        }

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        boolean hasTallColumn = false;
        boolean hasBed = false;

        LongIterator it = region.blocks().iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            RegionRecord existing = data.regionAt(key);
            if (existing != null && !existing.id().equals(region.id())) {
                return RegionInvalidReason.OVERLAPS_EXISTING;
            }

            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            cursor.set(x, y, z);

            boolean indoor = region.isIndoorBlock(key);

            if (!hasTallColumn && indoor && region.isIndoorBlock(BlockKeys.pack(x, y + 1, z))) {
                hasTallColumn = true;
            }

            if (isExposedToSky(level, x, y, z)) {
                return RegionInvalidReason.EXPOSED_TO_SKY;
            }

            BlockState state = level.getBlockState(cursor);
            if (isHazard(state)) {
                return RegionInvalidReason.HAZARD;
            }

            // NO_BED skips outdoor rooms (and separator blocks).
            if (!hasBed && indoor && CivilianBeds.isBedHead(state)) {
                hasBed = true;
            }

            // 6-adjacent hazard check (interior cells are checked directly by the main loop).
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                if (region.containsBlock(BlockKeys.pack(nx, ny, nz))) {
                    continue;
                }
                neighbor.set(nx, ny, nz);
                if (level.hasChunkAt(neighbor) && isHazard(level.getBlockState(neighbor))) {
                    return RegionInvalidReason.HAZARD;
                }
            }

            // Monster-spawn lighting check on spawnable floor spots (skips outdoor rooms and separators).
            if (indoor
                    && state.getCollisionShape(level, cursor).isEmpty()
                    && !state.is(BlockTags.WOOL_CARPETS)
                    && !region.containsBlock(BlockKeys.pack(x, y - 1, z))) {
                below.set(x, y - 1, z);
                BlockState belowState = level.getBlockState(below);
                if (belowState.isFaceSturdy(level, below, Direction.UP)
                        && level.getBrightness(LightLayer.BLOCK, cursor) < MIN_BLOCK_LIGHT) {
                    return RegionInvalidReason.TOO_DARK;
                }
            }
        }

        if (!hasTallColumn) {
            return RegionInvalidReason.TOO_SHORT;
        }
        if (!hasBed) {
            return RegionInvalidReason.NO_BED;
        }
        return RegionInvalidReason.NONE;
    }

    private HomeRegionScanner() {
    }
}
