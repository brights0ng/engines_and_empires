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
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/**
 * Flood-fill scanner, room manager, and validator for {@link RegionType#COOKHOUSE} regions (Bright, 2026-11-28).
 *
 * <p>Design rules:
 * <ul>
 *   <li>Created by right-clicking an unclaimed Smoker or Farm &amp; Charm cooking block ({@link #CREATE_TAG}) with the
 *       Administrative Ledger. Only the single room around that seed block is generated initially.</li>
 *   <li>Separators are {@link RoomSeparator#DOOR}, {@link RoomSeparator#TRAPDOOR}, and {@link RoomSeparator#FENCE_GATE}.
 *       Additional rooms are added by clicking blocks in the room beyond a separator while the Cookhouse is selected;
 *       every room in a Cookhouse must connect via a separator.</li>
 *   <li>Room typing: rooms with a cooking block ({@link #COOKING_TAG}, including Smoker, Furnace, and Farm &amp; Charm
 *       stations) are labelled {@link RoomLabel#KITCHEN}; rooms with a cooling block ({@link #COOLING_TAG}: Simple
 *       Spoilage Ice Chest or Cold Sweat Icebox) are labelled {@link RoomLabel#CELLAR}; other rooms are labelled simply
 *       {@link RoomLabel#INDOOR} or {@link RoomLabel#OUTDOOR}.</li>
 *   <li>Validation: no minimum volume or height requirements. A room containing BOTH cooking and cooling blocks is
 *       invalidated ({@link RegionInvalidReason#MIXED_KITCHEN_CELLAR}). A {@code KITCHEN} may be {@code INDOOR} or
 *       {@code OUTDOOR} (roofed), while a {@code CELLAR} invalidates if {@code OUTDOOR}
 *       ({@link RegionInvalidReason#CELLAR_OUTDOOR}). Every room must have monster-safe block light
 *       ({@link RegionInvalidReason#TOO_DARK}). The Cookhouse as a whole is valid as long as it has at least one valid
 *       {@code KITCHEN} room, all chunks staked, and no hazards.</li>
 * </ul>
 */
public final class CookhouseRegionScanner {

    /** Blocks that create or select a {@code COOKHOUSE} with the Administrative Ledger. */
    public static final TagKey<Block> CREATE_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_cookhouse_create"));

    /** Blocks that classify a room as {@link RoomLabel#KITCHEN} (includes vanilla Furnace in addition to {@link #CREATE_TAG}). */
    public static final TagKey<Block> COOKING_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_cookhouse_cooking"));

    /** Cooling blocks that classify a room as {@link RoomLabel#CELLAR} (Ice Chest / Cold Sweat Icebox). */
    public static final TagKey<Block> COOLING_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_cookhouse_cooling"));

    /** Crafting stations usable by Chefs inside a {@code COOKHOUSE} (vanilla Crafting Table). */
    public static final TagKey<Block> CRAFTING_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_cookhouse_crafting"));

    /** General storage blocks usable inside {@code COOKHOUSE} rooms (shared with {@code empire:region_storage}). */
    public static final TagKey<Block> STORAGE_TAG = FarmRegionScanner.STORAGE_TAG;

    /** Whitelisted air-interior blocks for {@code COOKHOUSE} flood fill. */
    public static final TagKey<Block> INTERIOR_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_cookhouse_interior"));

    /** Hazard blocks that abort {@code COOKHOUSE} flood fill and invalidate existing cookhouses. */
    public static final TagKey<Block> HAZARDS_TAG = TagKey.create(
            Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Empire.MODID, "region_cookhouse_hazards"));

    /** Minimum block light required on spawnable floor spots in every {@code COOKHOUSE} room. */
    public static final int MIN_BLOCK_LIGHT = HomeRegionScanner.MIN_BLOCK_LIGHT;

    /** All three separator categories separate {@code COOKHOUSE} rooms (doors, trapdoors, fence gates). */
    public static final Set<RoomSeparator> COOKHOUSE_SEPARATORS = EnumSet.allOf(RoomSeparator.class);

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

    public enum RemoveOutcome {
        NONE,
        REMOVED_ROOM,
        DELETED_REGION
    }

    public record RescanResult(Set<Long> blocks, List<RegionRecord.RoomRecord> rooms, Set<Long> separators,
                               long seed, RegionInvalidReason failure) {

        public boolean succeeded() {
            return failure == RegionInvalidReason.NONE && !blocks.isEmpty() && !rooms.isEmpty();
        }
    }

    private record EvaluatedRoom(Set<Long> blocks, Set<Long> passableAir, Set<RoomLabel> labels,
                                 List<Long> storageBlocks, long seed, boolean valid, RegionInvalidReason reason) {
    }

    /** True if {@code state} can create or select a {@link RegionType#COOKHOUSE} with the Administrative Ledger. */
    public static boolean isCreateBlock(BlockState state) {
        return state.is(CREATE_TAG);
    }

    /** True if {@code state} counts as a cooking block (labels room {@link RoomLabel#KITCHEN}). */
    public static boolean isCookingBlock(BlockState state) {
        return state.is(COOKING_TAG);
    }

    /** True if {@code state} counts as a cooling block (labels room {@link RoomLabel#CELLAR}). */
    public static boolean isCoolingBlock(BlockState state) {
        return state.is(COOLING_TAG);
    }

    /** True if {@code state} is a crafting station usable by Chefs (e.g. Crafting Table). */
    public static boolean isCraftingBlock(BlockState state) {
        return state.is(CRAFTING_TAG);
    }

    /** True if {@code state} is a storage or cooling container accessible to Chefs. */
    public static boolean isStorageOrCoolingBlock(BlockState state) {
        return state.is(STORAGE_TAG) || state.is(COOLING_TAG);
    }

    /** True if {@code state} is any cookhouse station or container attached as a leaf block around room air. */
    public static boolean isFunctionalBlock(BlockState state) {
        return isCookingBlock(state) || isCoolingBlock(state) || isCraftingBlock(state) || state.is(STORAGE_TAG);
    }

    /** True if {@code state} separates {@code COOKHOUSE} rooms (door, trapdoor, or fence gate). */
    public static boolean isSeparator(BlockState state) {
        return RegionRoomScanner.isSeparator(state, COOKHOUSE_SEPARATORS);
    }

    public static boolean isHazard(BlockState state) {
        return state.is(HAZARDS_TAG);
    }

    /**
     * True if {@code state} at {@code pos} is passable room interior for BFS propagation: air, climbables (ladders),
     * torches/lanterns/carpets, and non-fluid non-colliding blocks — excluding separators and solid/functional
     * stations/containers (which attach as non-propagating leaf blocks so walls of barrels/furnaces never leak).
     */
    public static boolean isPassableInterior(BlockGetter level, BlockPos pos, BlockState state) {
        if (isSeparator(state) || isFunctionalBlock(state)) {
            return false;
        }
        if (state.isAir() || state.is(INTERIOR_TAG) || state.is(BlockTags.CLIMBABLE)) {
            return true;
        }
        return state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty();
    }

    /**
     * Resolves an interior/functional click seed for adding an adjoining room to a selected {@code COOKHOUSE}: returns
     * {@code clickedPos} if it is a functional or passable-interior block (not a separator), otherwise tries
     * {@code clickedPos.relative(face)}.
     */
    @Nullable
    public static BlockPos resolveRoomClickSeed(BlockGetter level, BlockPos clickedPos, @Nullable Direction face) {
        BlockState state = level.getBlockState(clickedPos);
        if (isSeparator(state)) {
            return null;
        }
        if (isFunctionalBlock(state) || isPassableInterior(level, clickedPos, state)) {
            return clickedPos.immutable();
        }
        if (face != null) {
            BlockPos adj = clickedPos.relative(face);
            BlockState adjState = level.getBlockState(adj);
            if (!isSeparator(adjState) && (isFunctionalBlock(adjState) || isPassableInterior(level, adj, adjState))) {
                return adj.immutable();
            }
        }
        return null;
    }

    /**
     * Scans a brand-new single-room {@link RegionType#COOKHOUSE} seeded at a cooking creation block ({@link #CREATE_TAG}).
     * Does not register the resulting region in {@code data}.
     */
    public static ScanResult scanNewCookhouse(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                              BlockPos start, @Nullable Direction clickedFace, RegionOrigin origin) {
        if (!level.hasChunkAt(start) || !isCreateBlock(level.getBlockState(start))) {
            return new ScanResult(null, RegionInvalidReason.NO_KITCHEN);
        }
        long chunk = ChunkKeys.pack(start.getX() >> 4, start.getZ() >> 4);
        if (!empire.state().staked().contains(chunk)) {
            return new ScanResult(null, RegionInvalidReason.UNSTAKED);
        }
        if (data.regionAt(start) != null) {
            return new ScanResult(null, RegionInvalidReason.OVERLAPS_EXISTING);
        }

        EvaluatedRoom evaluated = scanSingleRoom(
                level, data, empire, start, clickedFace, null, LongSets.EMPTY_SET);
        if (evaluated == null) {
            return new ScanResult(null, RegionInvalidReason.EXPOSED_TO_SKY);
        }
        if (!evaluated.valid()) {
            return new ScanResult(null, evaluated.reason());
        }
        if (!evaluated.labels().contains(RoomLabel.KITCHEN)) {
            return new ScanResult(null, RegionInvalidReason.NO_KITCHEN);
        }

        RegionRecord.RoomRecord kitchen = new RegionRecord.RoomRecord(
                0, evaluated.seed(), evaluated.blocks(), evaluated.labels(), evaluated.storageBlocks(), null, true);
        RegionRecord candidate = new RegionRecord(
                UUID.randomUUID(), empire.id(), RegionType.COOKHOUSE, origin, evaluated.seed(), evaluated.blocks());
        candidate.setRoomRecords(List.of(kitchen), Set.of());
        return new ScanResult(candidate, RegionInvalidReason.NONE);
    }

    /**
     * Flood-fills a single adjoining room beyond a separator block (door, trapdoor, or fence gate) and adds it to
     * {@code cookhouse}. Rejects rooms not connected via a separator or failing room validation (mixed kitchen+cellar,
     * outdoor cellar, dark room, hazards, unstaked, too large).
     */
    public static AddRoomResult addRoom(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                        RegionRecord cookhouse, BlockPos clickedPos, @Nullable Direction clickedFace) {
        BlockPos seedPos = resolveRoomClickSeed(level, clickedPos, clickedFace);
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
        RegionRecord existingAtSeed = data.regionAt(seedPos);
        if (existingAtSeed != null) {
            return new AddRoomResult(null, RegionInvalidReason.OVERLAPS_EXISTING);
        }

        LongOpenHashSet existingRoomBlocks = collectAllRoomBlocks(cookhouse.rooms());
        EvaluatedRoom evaluated = scanSingleRoom(
                level, data, empire, seedPos, clickedFace, cookhouse.id(), existingRoomBlocks);
        if (evaluated == null) {
            return new AddRoomResult(null, RegionInvalidReason.EXPOSED_TO_SKY);
        }
        // Check separator connectivity first so unconnected clicks report NOT_CONNECTED clearly.
        Set<Long> bridgeSeps = findSeparatorsBetween(
                level, data, empire, cookhouse.id(), evaluated.blocks(), existingRoomBlocks);
        if (bridgeSeps.isEmpty()) {
            return new AddRoomResult(null, RegionInvalidReason.NOT_CONNECTED);
        }
        if (!evaluated.valid()) {
            return new AddRoomResult(null, evaluated.reason());
        }

        List<RegionRecord.RoomRecord> updatedRooms = new ArrayList<>(cookhouse.rooms().size() + 1);
        for (RegionRecord.RoomRecord r : cookhouse.rooms()) {
            updatedRooms.add(new RegionRecord.RoomRecord(
                    updatedRooms.size(), r.seed(), r.blocks(), r.labels(), r.storageBlocks(), null, r.isValid()));
        }
        RegionRecord.RoomRecord added = new RegionRecord.RoomRecord(
                updatedRooms.size(), evaluated.seed(), evaluated.blocks(), evaluated.labels(),
                evaluated.storageBlocks(), null, true);
        updatedRooms.add(added);

        Set<Long> allSeparators = collectConnectingSeparators(level, data, empire, cookhouse.id(), updatedRooms);
        Set<Long> allBlocks = unionRoomsAndSeparators(updatedRooms, allSeparators);

        data.replaceRegionBlocks(cookhouse, allBlocks);
        cookhouse.setRoomRecords(updatedRooms, allSeparators);
        cookhouse.setSeed(pickCookhouseSeed(level, updatedRooms, cookhouse.seed()));
        cookhouse.bumpRevision();
        data.setDirty();

        RegionManager.updateRegion(level, data, cookhouse, level.getGameTime());
        return new AddRoomResult(cookhouse.roomAt(seedPos), RegionInvalidReason.NONE);
    }

    /**
     * Removes the room containing {@code pos} from {@code cookhouse}, deleting {@code cookhouse} if no rooms remain.
     */
    public static RemoveOutcome removeRoomAt(ServerLevel level, EmpireSavedData data, RegionRecord cookhouse,
                                             BlockPos pos, long gameTime) {
        RegionRecord.RoomRecord target = cookhouse.roomAt(pos);
        if (target == null) {
            return RemoveOutcome.NONE;
        }

        List<RegionRecord.RoomRecord> candidates = new ArrayList<>();
        for (RegionRecord.RoomRecord room : cookhouse.rooms()) {
            if (room != target) {
                candidates.add(room);
            }
        }
        if (candidates.isEmpty()) {
            RegionManager.detachAllInhabitants(level, data, cookhouse);
            CivilianOccupations.detachAllWorkers(level, data, cookhouse);
            data.removeRegion(cookhouse.id());
            return RemoveOutcome.DELETED_REGION;
        }

        LongOpenHashSet keptSeparators = new LongOpenHashSet();
        LongIterator sepIt = cookhouse.separators().iterator();
        while (sepIt.hasNext()) {
            long sep = sepIt.nextLong();
            if (!isAdjacentToBlockSet(sep, target.blocks())) {
                keptSeparators.add(sep);
            }
        }

        List<RegionRecord.RoomRecord> remaining = filterConnectedRoomsBySet(candidates, keptSeparators, cookhouse.seed());
        if (remaining.isEmpty()) {
            RegionManager.detachAllInhabitants(level, data, cookhouse);
            CivilianOccupations.detachAllWorkers(level, data, cookhouse);
            data.removeRegion(cookhouse.id());
            return RemoveOutcome.DELETED_REGION;
        }

        List<Long> finalSeparators = new ArrayList<>();
        LongIterator ksIt = keptSeparators.iterator();
        while (ksIt.hasNext()) {
            long sep = ksIt.nextLong();
            int adj = 0;
            for (RegionRecord.RoomRecord room : remaining) {
                if (isAdjacentToBlockSet(sep, room.blocks())) {
                    adj++;
                    if (adj >= 2) {
                        finalSeparators.add(sep);
                        break;
                    }
                }
            }
        }

        Set<Long> allBlocks = new HashSet<>(finalSeparators);
        for (RegionRecord.RoomRecord room : remaining) {
            LongIterator bit = room.blocks().iterator();
            while (bit.hasNext()) {
                allBlocks.add(bit.nextLong());
            }
        }

        data.replaceRegionBlocks(cookhouse, allBlocks);
        cookhouse.setRoomRecords(remaining, finalSeparators);
        cookhouse.setSeed(pickCookhouseSeed(level, remaining, cookhouse.seed()));
        cookhouse.bumpRevision();
        data.setDirty();

        RegionManager.updateRegion(level, data, cookhouse, gameTime);
        return RemoveOutcome.REMOVED_ROOM;
    }

    /**
     * Auto-reshapes every room of {@code cookhouse} from its own seed (stopping at separators; merging rooms whose
     * separating wall/door was knocked down), re-classifies {@code KITCHEN}/{@code CELLAR}/{@code INDOOR}/{@code OUTDOOR}
     * labels and room-level validity, and validates that at least one valid {@code KITCHEN} room remains.
     */
    public static RescanResult rescan(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                      RegionRecord cookhouse) {
        List<RegionRecord.RoomRecord> oldRooms = cookhouse.rooms();
        if (oldRooms.isEmpty()) {
            return new RescanResult(Set.of(), List.of(), Set.of(), cookhouse.seed(), RegionInvalidReason.NO_KITCHEN);
        }

        // Order old rooms so primary/kitchen rooms claim shared-wall blocks first (deterministic precedence).
        List<RegionRecord.RoomRecord> ordered = new ArrayList<>(oldRooms);
        ordered.sort((a, b) -> {
            int pa = a.blocks().contains(cookhouse.seed()) ? 0 : (a.isKitchen() ? 1 : (a.isCellar() ? 2 : 3));
            int pb = b.blocks().contains(cookhouse.seed()) ? 0 : (b.isKitchen() ? 1 : (b.isCellar() ? 2 : 3));
            if (pa != pb) {
                return Integer.compare(pa, pb);
            }
            return Integer.compare(a.index(), b.index());
        });

        List<RegionRecord.RoomRecord> rescanned = new ArrayList<>(ordered.size());
        List<RegionInvalidReason> roomReasons = new ArrayList<>(ordered.size());
        LongOpenHashSet coveredAir = new LongOpenHashSet();
        LongOpenHashSet claimedBlocks = new LongOpenHashSet();

        for (RegionRecord.RoomRecord oldRoom : ordered) {
            long seed = resolveOldRoomSeed(level, oldRoom);
            if (seed == Long.MIN_VALUE) {
                continue;
            }
            if (!empire.state().staked().contains(BlockKeys.chunkKey(seed))) {
                return new RescanResult(Set.of(), List.of(), Set.of(), cookhouse.seed(), RegionInvalidReason.UNSTAKED);
            }
            // If this room's seed air was already absorbed by an earlier room (wall/separator removed), skip duplicate.
            if (coveredAir.contains(seed)) {
                continue;
            }
            EvaluatedRoom ev = scanSingleRoom(
                    level, data, empire, BlockPos.of(seed), null, cookhouse.id(), claimedBlocks);
            if (ev == null) {
                continue;
            }
            // Fatal structural errors invalidate the whole cookhouse immediately.
            if (ev.reason() == RegionInvalidReason.HAZARD
                    || ev.reason() == RegionInvalidReason.UNSTAKED
                    || ev.reason() == RegionInvalidReason.TOO_LARGE
                    || ev.reason() == RegionInvalidReason.OVERLAPS_EXISTING) {
                return new RescanResult(Set.of(), List.of(), Set.of(), cookhouse.seed(), ev.reason());
            }
            if (!ev.passableAir().isEmpty() && sharesAnyBlock(coveredAir, ev.passableAir())) {
                continue;
            }
            for (long k : ev.passableAir()) {
                coveredAir.add(k);
            }
            for (long k : ev.blocks()) {
                claimedBlocks.add(k);
            }
            rescanned.add(new RegionRecord.RoomRecord(
                    rescanned.size(), ev.seed(), ev.blocks(), ev.labels(), ev.storageBlocks(), null, ev.valid()));
            roomReasons.add(ev.reason());
        }

        if (rescanned.isEmpty()) {
            return new RescanResult(Set.of(), List.of(), Set.of(), cookhouse.seed(), RegionInvalidReason.NO_KITCHEN);
        }

        // Recompute connecting separators and keep rooms connected to the primary room.
        Set<Long> separators = collectConnectingSeparators(level, data, empire, cookhouse.id(), rescanned);
        List<RegionRecord.RoomRecord> connected = filterConnectedRooms(rescanned, separators, cookhouse.seed());
        if (connected.size() != rescanned.size()) {
            separators = collectConnectingSeparators(level, data, empire, cookhouse.id(), connected);
        }

        // Check whether at least one VALID KITCHEN room survives; if not, report the most specific kitchen failure.
        boolean hasValidKitchen = false;
        RegionInvalidReason kitchenFailure = RegionInvalidReason.NO_KITCHEN;
        List<RegionRecord.RoomRecord> indexed = new ArrayList<>(connected.size());
        for (RegionRecord.RoomRecord r : connected) {
            int origIdx = rescanned.indexOf(r);
            RegionInvalidReason rReason = origIdx >= 0 ? roomReasons.get(origIdx) : RegionInvalidReason.NONE;
            if (r.isKitchen()) {
                if (r.isValid()) {
                    hasValidKitchen = true;
                } else if (kitchenFailure == RegionInvalidReason.NO_KITCHEN) {
                    kitchenFailure = rReason != RegionInvalidReason.NONE ? rReason : RegionInvalidReason.NO_KITCHEN;
                }
            }
            indexed.add(new RegionRecord.RoomRecord(
                    indexed.size(), r.seed(), r.blocks(), r.labels(), r.storageBlocks(), null, r.isValid()));
        }

        long newSeed = pickCookhouseSeed(level, indexed, cookhouse.seed());
        Set<Long> allBlocks = unionRoomsAndSeparators(indexed, separators);

        // Verify all touched chunks are staked.
        for (long key : allBlocks) {
            if (!empire.state().staked().contains(BlockKeys.chunkKey(key))) {
                return new RescanResult(Set.of(), indexed, separators, newSeed, RegionInvalidReason.UNSTAKED);
            }
        }

        if (!hasValidKitchen) {
            return new RescanResult(Set.of(), indexed, separators, newSeed, kitchenFailure);
        }
        return new RescanResult(allBlocks, indexed, separators, newSeed, RegionInvalidReason.NONE);
    }

    /** Validates a fixed-bound {@link RegionType#COOKHOUSE} region (e.g. {@link RegionOrigin#MANUAL}). */
    public static RegionInvalidReason validate(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                               RegionRecord cookhouse) {
        LongIterator chunkIt = cookhouse.chunks().iterator();
        while (chunkIt.hasNext()) {
            if (!empire.state().staked().contains(chunkIt.nextLong())) {
                return RegionInvalidReason.UNSTAKED;
            }
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        LongIterator it = cookhouse.blocks().iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            RegionRecord existing = data.regionAt(key);
            if (existing != null && !existing.id().equals(cookhouse.id())) {
                return RegionInvalidReason.OVERLAPS_EXISTING;
            }
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            cursor.set(x, y, z);
            if (isHazard(level.getBlockState(cursor))) {
                return RegionInvalidReason.HAZARD;
            }
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                if (cookhouse.containsBlock(BlockKeys.pack(nx, ny, nz))) {
                    continue;
                }
                neighbor.set(nx, ny, nz);
                if (level.hasChunkAt(neighbor) && isHazard(level.getBlockState(neighbor))) {
                    return RegionInvalidReason.HAZARD;
                }
            }
        }
        boolean hasValidKitchen = false;
        for (RegionRecord.RoomRecord room : cookhouse.rooms()) {
            if (room.isKitchen() && room.isValid()) {
                hasValidKitchen = true;
                break;
            }
        }
        return hasValidKitchen ? RegionInvalidReason.NONE : RegionInvalidReason.NO_KITCHEN;
    }

    /**
     * Explains why a room inside {@code cookhouse} is invalid (for Ledger room-status feedback).
     */
    public static RegionInvalidReason diagnoseRoom(ServerLevel level, RegionRecord.RoomRecord room) {
        if (room.isValid()) {
            return RegionInvalidReason.NONE;
        }
        if (room.isKitchen() && room.isCellar()) {
            return RegionInvalidReason.MIXED_KITCHEN_CELLAR;
        }
        if (room.isCellar() && room.isOutdoor()) {
            return RegionInvalidReason.CELLAR_OUTDOOR;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos();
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
            BlockState state = level.getBlockState(cursor);
            if (isPassableInterior(level, cursor, state)
                    && state.getCollisionShape(level, cursor).isEmpty()
                    && !state.is(BlockTags.WOOL_CARPETS)
                    && !room.blocks().contains(BlockKeys.pack(x, y - 1, z))) {
                below.set(x, y - 1, z);
                if (level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)
                        && level.getBrightness(LightLayer.BLOCK, cursor) < MIN_BLOCK_LIGHT) {
                    return RegionInvalidReason.TOO_DARK;
                }
            }
        }
        return RegionInvalidReason.TOO_DARK;
    }

    // ---- Core single-room flood fill, leaf attachment & classification ----

    @Nullable
    private static EvaluatedRoom scanSingleRoom(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                                BlockPos seedPos, @Nullable Direction preferredFace,
                                                @Nullable UUID ignoreRegionId, LongSet excludedBlocks) {
        if (!level.hasChunkAt(seedPos)) {
            return new EvaluatedRoom(Set.of(), Set.of(), Set.of(), List.of(), seedPos.asLong(), false,
                    RegionInvalidReason.UNSTAKED);
        }
        BlockState seedState = level.getBlockState(seedPos);
        boolean seedIsFunctional = isFunctionalBlock(seedState);
        BlockPos airStart;
        if (isPassableInterior(level, seedPos, seedState)) {
            if (HomeRegionScanner.isExposedToSky(level, seedPos.getX(), seedPos.getY(), seedPos.getZ())) {
                return null;
            }
            airStart = seedPos;
        } else if (seedIsFunctional) {
            airStart = findAdjacentRoofedInterior(level, data, empire, seedPos, preferredFace, ignoreRegionId, excludedBlocks);
            if (airStart == null) {
                // Allow a 1-block roofed niche only if the functional block itself is under a roof.
                if (HomeRegionScanner.isExposedToSky(level, seedPos.getX(), seedPos.getY(), seedPos.getZ())) {
                    return null;
                }
            }
        } else {
            return null;
        }

        Set<Long> passableAir;
        if (airStart != null) {
            RegionFloodFill.Result fill = RegionFloodFill.fill(
                    airStart.getX(), airStart.getY(), airStart.getZ(),
                    RegionRules.COOKHOUSE_ROOM_MAX_BLOCKS,
                    (x, y, z) -> {
                        BlockPos p = new BlockPos(x, y, z);
                        if (!level.hasChunkAt(p)) {
                            return RegionFloodFill.Cell.BOUNDARY;
                        }
                        BlockState st = level.getBlockState(p);
                        if (isHazard(st)) {
                            return RegionFloodFill.Cell.HAZARD;
                        }
                        if (isSeparator(st)) {
                            return RegionFloodFill.Cell.BOUNDARY;
                        }
                        long chunk = ChunkKeys.pack(x >> 4, z >> 4);
                        if (!empire.state().staked().contains(chunk)) {
                            return RegionFloodFill.Cell.BOUNDARY;
                        }
                        long key = BlockKeys.pack(x, y, z);
                        if (excludedBlocks.contains(key)) {
                            return RegionFloodFill.Cell.BOUNDARY;
                        }
                        RegionRecord owner = data.regionAt(key);
                        if (owner != null && !owner.id().equals(ignoreRegionId)) {
                            return RegionFloodFill.Cell.BOUNDARY;
                        }
                        if (HomeRegionScanner.isExposedToSky(level, x, y, z)) {
                            return RegionFloodFill.Cell.BOUNDARY;
                        }
                        return isPassableInterior(level, p, st)
                                ? RegionFloodFill.Cell.INCLUDE
                                : RegionFloodFill.Cell.BOUNDARY;
                    });
            if (!fill.succeeded()) {
                return new EvaluatedRoom(Set.of(), Set.of(), Set.of(), List.of(), seedPos.asLong(), false,
                        fill.failure());
            }
            passableAir = fill.blocks();
        } else {
            passableAir = Set.of();
        }

        // Attach functional stations/containers bordering the room's passable air (leaf blocks, never leaking).
        Set<Long> roomBlocks = new HashSet<>(passableAir);
        long forcedSeedKey = seedIsFunctional ? seedPos.asLong() : Long.MIN_VALUE;
        if (seedIsFunctional && !excludedBlocks.contains(forcedSeedKey)) {
            roomBlocks.add(forcedSeedKey);
        }
        attachFunctionalLeaves(level, data, empire, ignoreRegionId, excludedBlocks, passableAir, roomBlocks, forcedSeedKey);

        if (roomBlocks.size() > RegionRules.COOKHOUSE_ROOM_MAX_BLOCKS) {
            return new EvaluatedRoom(Set.of(), Set.of(), Set.of(), List.of(), seedPos.asLong(), false,
                    RegionInvalidReason.TOO_LARGE);
        }

        // Check hazards inside or 6-adjacent to any block of the room.
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos neighbor = new BlockPos.MutableBlockPos();
        boolean hasCooking = false;
        boolean hasCooling = false;
        List<Long> storage = new ArrayList<>();

        for (long key : roomBlocks) {
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            cursor.set(x, y, z);
            if (!level.hasChunkAt(cursor)) {
                continue;
            }
            BlockState state = level.getBlockState(cursor);
            if (isHazard(state)) {
                return new EvaluatedRoom(Set.of(), Set.of(), Set.of(), List.of(), seedPos.asLong(), false,
                        RegionInvalidReason.HAZARD);
            }
            if (isCookingBlock(state)) {
                hasCooking = true;
            }
            if (isCoolingBlock(state)) {
                hasCooling = true;
            }
            if (isStorageOrCoolingBlock(state)) {
                storage.add(key);
            }
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                if (roomBlocks.contains(BlockKeys.pack(nx, ny, nz))) {
                    continue;
                }
                neighbor.set(nx, ny, nz);
                if (level.hasChunkAt(neighbor) && isHazard(level.getBlockState(neighbor))) {
                    return new EvaluatedRoom(Set.of(), Set.of(), Set.of(), List.of(), seedPos.asLong(), false,
                            RegionInvalidReason.HAZARD);
                }
            }
        }

        boolean outdoor = isRoomOutdoor(level, passableAir.isEmpty() ? roomBlocks : passableAir);
        EnumSet<RoomLabel> labels = EnumSet.of(outdoor ? RoomLabel.OUTDOOR : RoomLabel.INDOOR);
        if (hasCooking) {
            labels.add(RoomLabel.KITCHEN);
        }
        if (hasCooling) {
            labels.add(RoomLabel.CELLAR);
        }

        RegionInvalidReason reason = RegionInvalidReason.NONE;
        if (hasCooking && hasCooling) {
            reason = RegionInvalidReason.MIXED_KITCHEN_CELLAR;
        } else if (hasCooling && outdoor) {
            reason = RegionInvalidReason.CELLAR_OUTDOOR;
        } else if (!hasMonsterSafeLighting(level, passableAir)) {
            reason = RegionInvalidReason.TOO_DARK;
        }

        long chosenSeed = pickRoomSeed(level, roomBlocks, seedPos.asLong(), hasCooking, hasCooling);
        return new EvaluatedRoom(roomBlocks, passableAir, labels, storage, chosenSeed,
                reason == RegionInvalidReason.NONE, reason);
    }

    @Nullable
    private static BlockPos findAdjacentRoofedInterior(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                                       BlockPos pos, @Nullable Direction preferredFace,
                                                       @Nullable UUID ignoreRegionId, LongSet excludedBlocks) {
        List<Direction> dirs = new ArrayList<>(6);
        if (preferredFace != null) {
            dirs.add(preferredFace);
        }
        for (Direction d : Direction.Plane.HORIZONTAL) {
            if (!dirs.contains(d)) {
                dirs.add(d);
            }
        }
        if (!dirs.contains(Direction.UP)) {
            dirs.add(Direction.UP);
        }
        if (!dirs.contains(Direction.DOWN)) {
            dirs.add(Direction.DOWN);
        }
        for (Direction d : dirs) {
            BlockPos adj = pos.relative(d);
            if (!level.hasChunkAt(adj)) {
                continue;
            }
            long key = adj.asLong();
            if (excludedBlocks.contains(key)) {
                continue;
            }
            if (!empire.state().staked().contains(ChunkKeys.pack(adj.getX() >> 4, adj.getZ() >> 4))) {
                continue;
            }
            RegionRecord owner = data.regionAt(key);
            if (owner != null && !owner.id().equals(ignoreRegionId)) {
                continue;
            }
            if (HomeRegionScanner.isExposedToSky(level, adj.getX(), adj.getY(), adj.getZ())) {
                continue;
            }
            BlockState st = level.getBlockState(adj);
            if (isPassableInterior(level, adj, st)) {
                return adj;
            }
        }
        return null;
    }

    private static void attachFunctionalLeaves(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                               @Nullable UUID ignoreRegionId, LongSet excludedBlocks,
                                               Set<Long> passableAir, Set<Long> roomBlocks, long forcedSeedKey) {
        Set<Long> candidates = new HashSet<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (long key : passableAir) {
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                long nKey = BlockKeys.pack(nx, ny, nz);
                if (passableAir.contains(nKey) || excludedBlocks.contains(nKey) || candidates.contains(nKey)) {
                    continue;
                }
                if (!empire.state().staked().contains(ChunkKeys.pack(nx >> 4, nz >> 4))) {
                    continue;
                }
                RegionRecord owner = data.regionAt(nKey);
                if (owner != null && !owner.id().equals(ignoreRegionId)) {
                    continue;
                }
                cursor.set(nx, ny, nz);
                if (!level.hasChunkAt(cursor)) {
                    continue;
                }
                BlockState state = level.getBlockState(cursor);
                if (isFunctionalBlock(state) && functionalBlockFacesRoom(cursor, state, passableAir, nKey == forcedSeedKey)) {
                    candidates.add(nKey);
                }
            }
        }
        roomBlocks.addAll(candidates);

        // Also attach the partner half of any attached double chest (if staked and unclaimed).
        List<Long> chestPartners = new ArrayList<>();
        for (long key : candidates) {
            cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
            BlockState state = level.getBlockState(cursor);
            if (state.getBlock() instanceof ChestBlock && state.hasProperty(ChestBlock.TYPE)
                    && state.getValue(ChestBlock.TYPE) != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
                Direction connected = ChestBlock.getConnectedDirection(state);
                BlockPos partner = cursor.relative(connected);
                long pKey = partner.asLong();
                if (!roomBlocks.contains(pKey) && !excludedBlocks.contains(pKey)
                        && empire.state().staked().contains(ChunkKeys.pack(partner.getX() >> 4, partner.getZ() >> 4))) {
                    RegionRecord owner = data.regionAt(pKey);
                    if ((owner == null || owner.id().equals(ignoreRegionId))
                            && level.hasChunkAt(partner)
                            && level.getBlockState(partner).is(state.getBlock())) {
                        chestPartners.add(pKey);
                    }
                }
            }
        }
        roomBlocks.addAll(chestPartners);
    }

    /**
     * Prevents a functional block embedded in a shared partition wall facing Room A from being falsely claimed by Room B
     * behind it: freestanding blocks ({@code >= 2} air neighbors in the room), blocks whose front/top faces this room,
     * directionless blocks (e.g. crafting table), and the explicit clicked seed block attach cleanly.
     */
    private static boolean functionalBlockFacesRoom(BlockPos pos, BlockState state, Set<Long> passableAir,
                                                    boolean isForcedSeed) {
        if (isForcedSeed) {
            return true;
        }
        int airNeighbors = 0;
        for (int i = 0; i < 6; i++) {
            if (passableAir.contains(BlockKeys.pack(pos.getX() + DX[i], pos.getY() + DY[i], pos.getZ() + DZ[i]))) {
                airNeighbors++;
            }
        }
        if (airNeighbors >= 2) {
            return true;
        }
        if (passableAir.contains(pos.above().asLong())) {
            return true;
        }
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            Direction front = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
            return passableAir.contains(pos.relative(front).asLong());
        }
        if (state.hasProperty(BlockStateProperties.FACING)) {
            Direction front = state.getValue(BlockStateProperties.FACING);
            return passableAir.contains(pos.relative(front).asLong());
        }
        return true;
    }

    private static boolean isRoomOutdoor(ServerLevel level, Set<Long> interiorBlocks) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (long key : interiorBlocks) {
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            if (HomeRegionScanner.isExposedToSky(level, x, y, z)) {
                return true;
            }
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                long nKey = BlockKeys.pack(nx, ny, nz);
                if (interiorBlocks.contains(nKey)) {
                    continue;
                }
                cursor.set(nx, ny, nz);
                if (!level.hasChunkAt(cursor) || !HomeRegionScanner.isExposedToSky(level, nx, ny, nz)) {
                    continue;
                }
                BlockState state = level.getBlockState(cursor);
                if (!isSeparator(state) && isPassableInterior(level, cursor, state)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasMonsterSafeLighting(ServerLevel level, Set<Long> passableAir) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos();
        for (long key : passableAir) {
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            if (passableAir.contains(BlockKeys.pack(x, y - 1, z))) {
                continue;
            }
            cursor.set(x, y, z);
            if (!level.hasChunkAt(cursor)) {
                continue;
            }
            BlockState state = level.getBlockState(cursor);
            if (!state.getCollisionShape(level, cursor).isEmpty() || state.is(BlockTags.WOOL_CARPETS)) {
                continue;
            }
            below.set(x, y - 1, z);
            if (level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)
                    && level.getBrightness(LightLayer.BLOCK, cursor) < MIN_BLOCK_LIGHT) {
                return false;
            }
        }
        return true;
    }

    private static long pickRoomSeed(ServerLevel level, Set<Long> roomBlocks, long preferred,
                                     boolean hasCooking, boolean hasCooling) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        if (hasCooking) {
            if (roomBlocks.contains(preferred)) {
                cursor.set(BlockKeys.getX(preferred), BlockKeys.getY(preferred), BlockKeys.getZ(preferred));
                if (level.hasChunkAt(cursor) && isCreateBlock(level.getBlockState(cursor))) {
                    return preferred;
                }
            }
            long bestCreate = Long.MAX_VALUE;
            boolean foundCreate = false;
            long bestCook = Long.MAX_VALUE;
            boolean foundCook = false;
            for (long key : roomBlocks) {
                cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
                if (!level.hasChunkAt(cursor)) {
                    continue;
                }
                BlockState st = level.getBlockState(cursor);
                if (isCreateBlock(st)) {
                    if (!foundCreate || key < bestCreate) {
                        bestCreate = key;
                        foundCreate = true;
                    }
                } else if (isCookingBlock(st)) {
                    if (!foundCook || key < bestCook) {
                        bestCook = key;
                        foundCook = true;
                    }
                }
            }
            if (foundCreate) {
                return bestCreate;
            }
            if (foundCook) {
                return bestCook;
            }
        }
        if (hasCooling) {
            long bestCool = Long.MAX_VALUE;
            boolean foundCool = false;
            for (long key : roomBlocks) {
                cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
                if (level.hasChunkAt(cursor) && isCoolingBlock(level.getBlockState(cursor))) {
                    if (!foundCool || key < bestCool) {
                        bestCool = key;
                        foundCool = true;
                    }
                }
            }
            if (foundCool) {
                return bestCool;
            }
        }
        return roomBlocks.contains(preferred) ? preferred : (roomBlocks.isEmpty() ? preferred : roomBlocks.iterator().next());
    }

    private static long resolveOldRoomSeed(ServerLevel level, RegionRecord.RoomRecord oldRoom) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        long cur = oldRoom.seed();
        cursor.set(BlockKeys.getX(cur), BlockKeys.getY(cur), BlockKeys.getZ(cur));
        if (level.hasChunkAt(cursor)) {
            BlockState st = level.getBlockState(cursor);
            if (!isSeparator(st) && (isFunctionalBlock(st) || isPassableInterior(level, cursor, st))) {
                return cur;
            }
        }
        long bestCreate = Long.MAX_VALUE;
        boolean foundCreate = false;
        long bestFunc = Long.MAX_VALUE;
        boolean foundFunc = false;
        long bestAir = Long.MAX_VALUE;
        boolean foundAir = false;
        LongIterator it = oldRoom.blocks().iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            cursor.set(BlockKeys.getX(key), BlockKeys.getY(key), BlockKeys.getZ(key));
            if (!level.hasChunkAt(cursor)) {
                continue;
            }
            BlockState st = level.getBlockState(cursor);
            if (isSeparator(st)) {
                continue;
            }
            if (isCreateBlock(st)) {
                if (!foundCreate || key < bestCreate) {
                    bestCreate = key;
                    foundCreate = true;
                }
            } else if (isFunctionalBlock(st)) {
                if (!foundFunc || key < bestFunc) {
                    bestFunc = key;
                    foundFunc = true;
                }
            } else if (isPassableInterior(level, cursor, st)
                    && !HomeRegionScanner.isExposedToSky(level, cursor.getX(), cursor.getY(), cursor.getZ())) {
                if (!foundAir || key < bestAir) {
                    bestAir = key;
                    foundAir = true;
                }
            }
        }
        if (foundCreate) {
            return bestCreate;
        }
        if (foundFunc) {
            return bestFunc;
        }
        return foundAir ? bestAir : Long.MIN_VALUE;
    }

    private static long pickCookhouseSeed(ServerLevel level, List<RegionRecord.RoomRecord> rooms, long currentSeed) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (RegionRecord.RoomRecord r : rooms) {
            if (r.isKitchen() && r.isValid() && r.blocks().contains(currentSeed)) {
                cursor.set(BlockKeys.getX(currentSeed), BlockKeys.getY(currentSeed), BlockKeys.getZ(currentSeed));
                if (level.hasChunkAt(cursor) && isCreateBlock(level.getBlockState(cursor))) {
                    return currentSeed;
                }
            }
        }
        for (RegionRecord.RoomRecord r : rooms) {
            if (r.isKitchen() && r.isValid()) {
                return r.seed();
            }
        }
        for (RegionRecord.RoomRecord r : rooms) {
            if (r.isKitchen()) {
                return r.seed();
            }
        }
        return rooms.isEmpty() ? currentSeed : rooms.get(0).seed();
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

    private static List<RegionRecord.RoomRecord> filterConnectedRooms(List<RegionRecord.RoomRecord> rooms,
                                                                      Set<Long> separators, long seed) {
        if (rooms.size() <= 1) {
            return rooms;
        }
        int anchor = pickAnchorIndex(rooms, seed);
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

    private static List<RegionRecord.RoomRecord> filterConnectedRoomsBySet(List<RegionRecord.RoomRecord> rooms,
                                                                           LongSet separators, long seed) {
        if (rooms.size() <= 1) {
            return rooms;
        }
        int anchor = pickAnchorIndex(rooms, seed);
        boolean[] visited = new boolean[rooms.size()];
        Deque<Integer> queue = new ArrayDeque<>();
        visited[anchor] = true;
        queue.add(anchor);
        while (!queue.isEmpty()) {
            RegionRecord.RoomRecord cur = rooms.get(queue.poll());
            LongIterator it = separators.iterator();
            while (it.hasNext()) {
                long sep = it.nextLong();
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

    private static int pickAnchorIndex(List<RegionRecord.RoomRecord> rooms, long seed) {
        for (int i = 0; i < rooms.size(); i++) {
            if (rooms.get(i).isKitchen() && rooms.get(i).isValid() && rooms.get(i).blocks().contains(seed)) {
                return i;
            }
        }
        for (int i = 0; i < rooms.size(); i++) {
            if (rooms.get(i).isKitchen() && rooms.get(i).isValid()) {
                return i;
            }
        }
        for (int i = 0; i < rooms.size(); i++) {
            if (rooms.get(i).isKitchen()) {
                return i;
            }
        }
        return 0;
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

    private CookhouseRegionScanner() {
    }
}
