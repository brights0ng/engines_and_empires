// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import javax.annotation.Nullable;

import dev.brights0ng.empire.EmpireContent;
import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.data.EmpireRecord;
import dev.brights0ng.empire.data.RegionRecord;
import dev.brights0ng.empire.data.WorkAssignment;
import dev.brights0ng.empire.region.FisheryRegionScanner;
import dev.brights0ng.empire.rules.BlockKeys;
import dev.brights0ng.empire.rules.CivilianPreferences.Activity;
import dev.brights0ng.empire.rules.Occupation;
import dev.brights0ng.empire.rules.RegionType;
import it.unimi.dsi.fastutil.longs.LongIterator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;

/**
 * Shared short-TTL scanner, dock/waters fishing-spot resolver, escaped-fish tracker, and storage analyzer for a
 * {@link Occupation#FISHER}'s assigned {@link RegionType#FISHERY}.
 */
public final class FishWorkScanner {

    private static final long CACHE_TTL_TICKS = 20L;
    private static final double MIN_CAST_DIST_SQ = 1.5 * 1.5;
    private static final double IDEAL_CAST_DIST = 4.5;
    private static final double MAX_CAST_DIST_SQ = 10.5 * 10.5;
    private static final double OUTWARD_WATER_RADIUS_SQ = 8.0 * 8.0;

    public record FishingSpot(
            BlockPos dockPos,
            BlockPos standPos,
            double standY,
            BlockPos waterSurfacePos,
            int watersBlockCount,
            int dockRoomIndex
    ) {
    }

    public record FisherySnapshot(
            @Nullable RegionRecord fishery,
            List<FishingSpot> fishingSpots,
            List<BlockPos> storageBlocks,
            boolean hasRodInShed,
            List<ItemEntity> strayDrops
    ) {
        public static final FisherySnapshot EMPTY = new FisherySnapshot(null, List.of(), List.of(), false, List.of());

        public boolean valid() {
            return fishery != null && fishery.valid();
        }

        public boolean hasFishingSpots() {
            return !fishingSpots.isEmpty();
        }
    }

    @Nullable
    private FisherySnapshot cached;
    private long cachedGameTime = Long.MIN_VALUE;
    private long cachedRevision = Long.MIN_VALUE;
    private boolean inventoryOverflowed;
    @Nullable
    private UUID escapedFishId;

    public void invalidate() {
        cached = null;
        cachedGameTime = Long.MIN_VALUE;
        cachedRevision = Long.MIN_VALUE;
    }

    public boolean isInventoryOverflowed(CivilianEntity civ) {
        if (inventoryOverflowed && FarmWorkScanner.hasEmptyPocketSlot(civ)) {
            inventoryOverflowed = false;
        }
        return inventoryOverflowed;
    }

    public void flagInventoryOverflow() {
        inventoryOverflowed = true;
    }

    public void clearInventoryOverflow() {
        inventoryOverflowed = false;
    }

    public void trackEscapedFish(@Nullable Mob fish) {
        this.escapedFishId = fish != null && fish.isAlive() ? fish.getUUID() : null;
    }

    public void clearEscapedFish() {
        this.escapedFishId = null;
    }

    @Nullable
    public Mob resolveEscapedFish(ServerLevel level, CivilianEntity civ) {
        if (escapedFishId == null) {
            return null;
        }
        Entity entity = level.getEntity(escapedFishId);
        if (entity instanceof Mob mob && mob.isAlive() && !mob.isRemoved()
                && mob.distanceToSqr(civ) <= 16.0 * 16.0) {
            return mob;
        }
        escapedFishId = null;
        return null;
    }

    public FisherySnapshot scan(AiContext ctx) {
        WorkAssignment work = ctx.civilian().workAssignment();
        EmpireRecord empire = ctx.empire();
        if (work == null || !work.isOccupation() || work.occupation() != Occupation.FISHER
                || work.workplaceRegionId() == null || empire == null) {
            return FisherySnapshot.EMPTY;
        }
        RegionRecord fishery = ctx.data().region(work.workplaceRegionId());
        if (fishery == null || !fishery.valid() || fishery.type() != RegionType.FISHERY
                || !fishery.empireId().equals(empire.id())) {
            return FisherySnapshot.EMPTY;
        }
        long now = ctx.level().getGameTime();
        if (cached != null && cached.fishery() == fishery
                && cachedRevision == fishery.revision()
                && (now - cachedGameTime) < CACHE_TTL_TICKS) {
            return cached;
        }
        cached = buildSnapshot(ctx.level(), fishery);
        cachedGameTime = now;
        cachedRevision = fishery.revision();
        return cached;
    }

    private static FisherySnapshot buildSnapshot(ServerLevel level, RegionRecord fishery) {
        List<BlockPos> storageBlocks = new ArrayList<>();
        boolean hasRodInShed = false;
        LongIterator sit = fishery.storageBlocks().iterator();
        while (sit.hasNext()) {
            BlockPos pos = BlockPos.of(sit.nextLong());
            if (!level.hasChunkAt(pos)) {
                continue;
            }
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
            if (handler == null) {
                continue;
            }
            storageBlocks.add(pos);
            if (!hasRodInShed) {
                for (int slot = 0; slot < handler.getSlots(); slot++) {
                    if (FishingItems.isFishingRod(handler.getStackInSlot(slot))) {
                        hasRodInShed = true;
                        break;
                    }
                }
            }
        }

        // Collect all surface water blocks from WATERS rooms (water block whose above() is open air, not under a dock).
        List<RegionRecord.RoomRecord> rooms = fishery.rooms();
        List<SurfaceWater> surfaceWaters = new ArrayList<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos above = new BlockPos.MutableBlockPos();

        for (RegionRecord.RoomRecord room : rooms) {
            if (!room.isWaters() || !room.isValid()) {
                continue;
            }
            int roomSize = room.blockCount();
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                int x = BlockKeys.getX(key);
                int y = BlockKeys.getY(key);
                int z = BlockKeys.getZ(key);
                cursor.set(x, y, z);
                above.set(x, y + 1, z);
                if (!level.hasChunkAt(cursor)) {
                    continue;
                }
                if (FisheryRegionScanner.isOpenWaterCandidate(level, cursor, level.getBlockState(cursor))
                        && level.getBlockState(above).isAir()) {
                    surfaceWaters.add(new SurfaceWater(cursor.immutable(), roomSize));
                }
            }
        }

        // Collect standable fishing spots directly atop valid DOCK blocks.
        List<FishingSpot> fishingSpots = new ArrayList<>();
        int dockMinX = Integer.MAX_VALUE, dockMinY = Integer.MAX_VALUE, dockMinZ = Integer.MAX_VALUE;
        int dockMaxX = Integer.MIN_VALUE, dockMaxY = Integer.MIN_VALUE, dockMaxZ = Integer.MIN_VALUE;
        boolean hasDocks = false;
        Set<Long> seenStandSpots = new HashSet<>();

        for (int roomIndex = 0; roomIndex < rooms.size(); roomIndex++) {
            RegionRecord.RoomRecord room = rooms.get(roomIndex);
            if (!room.isDock() || !room.isValid()) {
                continue;
            }
            hasDocks = true;
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                int x = BlockKeys.getX(key);
                int y = BlockKeys.getY(key);
                int z = BlockKeys.getZ(key);
                if (x < dockMinX) dockMinX = x;
                if (y < dockMinY) dockMinY = y;
                if (z < dockMinZ) dockMinZ = z;
                if (x > dockMaxX) dockMaxX = x;
                if (y > dockMaxY) dockMaxY = y;
                if (z > dockMaxZ) dockMaxZ = z;

                BlockPos dockPos = new BlockPos(x, y, z);
                if (!seenStandSpots.add(dockPos.asLong())) {
                    continue;
                }
                double standY = dockStandTopY(level, dockPos);
                if (Double.isNaN(standY)) {
                    continue;
                }
                BlockPos standPos = BlockPos.containing(x + 0.5, standY, z + 0.5);
                SurfaceWater bestWater = pickBestCastTarget(level, dockPos, standY, surfaceWaters);
                if (bestWater != null) {
                    fishingSpots.add(new FishingSpot(
                            dockPos, standPos, standY,
                            bestWater.pos(), bestWater.watersBlockCount(), roomIndex));
                }
            }
        }

        // Collect stray fishing drops around docks and shed storage blocks.
        List<ItemEntity> strayDrops = new ArrayList<>();
        Set<Integer> seenDropIds = new HashSet<>();
        if (hasDocks) {
            AABB dockBox = new AABB(dockMinX - 2.5, dockMinY - 1.0, dockMinZ - 2.5,
                    dockMaxX + 3.5, dockMaxY + 3.5, dockMaxZ + 3.5);
            for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, dockBox)) {
                if (item.isAlive() && !item.getItem().isEmpty()
                        && FishingItems.isFishingCatch(item.getItem())
                        && seenDropIds.add(item.getId())) {
                    strayDrops.add(item);
                }
            }
        }
        for (BlockPos storagePos : storageBlocks) {
            AABB shedBox = new AABB(storagePos).inflate(2.5, 1.5, 2.5);
            for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, shedBox)) {
                if (item.isAlive() && !item.getItem().isEmpty()
                        && FishingItems.isFishingCatch(item.getItem())
                        && seenDropIds.add(item.getId())) {
                    strayDrops.add(item);
                }
            }
        }

        return new FisherySnapshot(fishery, fishingSpots, storageBlocks, hasRodInShed, strayDrops);
    }

    private record SurfaceWater(BlockPos pos, int watersBlockCount) {
    }

    /**
     * Returns the walkable surface Y coordinate on top of {@code dockPos}, or {@link Double#NaN} if the dock block
     * cannot be safely stood on. Supports waterlogged top slabs, stairs, and top trapdoors in addition to full dock
     * blocks while rejecting fences/walls, submerged bottom slabs, narrow open trapdoors, and blocked headroom.
     */
    public static double dockStandTopY(ServerLevel level, BlockPos dockPos) {
        if (!level.hasChunkAt(dockPos)) {
            return Double.NaN;
        }
        BlockState floor = level.getBlockState(dockPos);
        if (floor.is(Blocks.MAGMA_BLOCK) || floor.is(Blocks.CACTUS)
                || floor.is(BlockTags.FIRE) || floor.is(BlockTags.CAMPFIRES)
                || isBonfireBlock(floor)) {
            return Double.NaN;
        }
        VoxelShape shape = floor.getCollisionShape(level, dockPos);
        if (shape.isEmpty()) {
            return Double.NaN;
        }
        AABB bounds = shape.bounds();
        double maxY = bounds.maxY;
        if (maxY < 0.5 || maxY > 1.0) {
            return Double.NaN;
        }
        if (bounds.getXsize() < 0.5 || bounds.getZsize() < 0.5) {
            return Double.NaN;
        }
        if (FisheryRegionScanner.isWaterlogged(floor) && maxY < 0.875) {
            // Submerged waterlogged bottom slab sits below the water surface.
            return Double.NaN;
        }
        BlockPos feet = dockPos.above();
        BlockPos head = feet.above();
        if (!isClearAirSpace(level, feet) || !isClearAirSpace(level, head)) {
            return Double.NaN;
        }
        return dockPos.getY() + maxY;
    }

    private static boolean isClearAirSpace(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        return state.getCollisionShape(level, pos).isEmpty()
                && state.getFluidState().isEmpty()
                && !state.is(BlockTags.FIRE)
                && !state.is(BlockTags.CAMPFIRES)
                && !isBonfireBlock(state);
    }

    private static boolean isBonfireBlock(BlockState state) {
        return state.is(EmpireContent.BONFIRE.get()) || state.is(EmpireContent.BONFIRE_PART.get());
    }

    /**
     * Picks an unobstructed open-surface water block from {@code dockPos}, strongly aligned with the outward direction
     * of the surrounding {@code WATERS} so fishers face and cast straight out into the water rather than sideways.
     */
    @Nullable
    private static SurfaceWater pickBestCastTarget(ServerLevel level, BlockPos dockPos, double standY,
                                                   List<SurfaceWater> surfaceWaters) {
        if (surfaceWaters.isEmpty()) {
            return null;
        }
        // Compute outward unit vector toward nearby open surface waters.
        double sumX = 0.0;
        double sumZ = 0.0;
        for (SurfaceWater sw : surfaceWaters) {
            double dx = sw.pos().getX() - dockPos.getX();
            double dz = sw.pos().getZ() - dockPos.getZ();
            double d2 = dx * dx + dz * dz;
            if (d2 >= 1.0 && d2 <= OUTWARD_WATER_RADIUS_SQ) {
                double d = Math.sqrt(d2);
                double weight = 1.0 / d;
                sumX += (dx / d) * weight;
                sumZ += (dz / d) * weight;
            }
        }
        double outLen = Math.hypot(sumX, sumZ);
        double outX = outLen > 1e-4 ? sumX / outLen : 0.0;
        double outZ = outLen > 1e-4 ? sumZ / outLen : 0.0;
        boolean hasOutDir = outLen > 1e-4;

        Vec3 eye = new Vec3(dockPos.getX() + 0.5, standY + 1.5, dockPos.getZ() + 0.5);
        SurfaceWater bestClear = null;
        double bestClearScore = Double.MAX_VALUE;
        SurfaceWater bestFallback = null;
        double bestFallbackScore = Double.MAX_VALUE;

        for (SurfaceWater sw : surfaceWaters) {
            double dx = sw.pos().getX() - dockPos.getX();
            double dy = sw.pos().getY() - dockPos.getY();
            double dz = sw.pos().getZ() - dockPos.getZ();
            if (dy > 1.5 || dy < -6.5) {
                continue;
            }
            double horizSq = dx * dx + dz * dz;
            if (horizSq < MIN_CAST_DIST_SQ || horizSq > MAX_CAST_DIST_SQ) {
                continue;
            }
            double dist = Math.sqrt(horizSq);
            double alignPenalty = 0.0;
            if (hasOutDir) {
                double dot = (dx / dist) * outX + (dz / dist) * outZ;
                alignPenalty = (1.0 - dot) * 4.0;
            }
            double score = Math.abs(dist - IDEAL_CAST_DIST) + alignPenalty + Math.abs(dy) * 0.5;
            if (hasClearCastLine(level, eye, sw.pos())) {
                if (bestClear == null || score < bestClearScore) {
                    bestClear = sw;
                    bestClearScore = score;
                }
            } else if (bestFallback == null || score < bestFallbackScore) {
                bestFallback = sw;
                bestFallbackScore = score;
            }
        }
        if (bestClear != null) {
            return bestClear;
        }
        if (bestFallback != null) {
            return bestFallback;
        }
        // Tight pond fallback: allow immediate adjacent surface water block.
        for (SurfaceWater sw : surfaceWaters) {
            double d2 = sw.pos().distSqr(dockPos);
            if (d2 >= 0.5 && d2 <= MAX_CAST_DIST_SQ && (bestFallback == null || d2 < bestFallbackScore)) {
                bestFallback = sw;
                bestFallbackScore = d2;
            }
        }
        return bestFallback;
    }

    private static boolean hasClearCastLine(ServerLevel level, Vec3 eye, BlockPos waterSurfacePos) {
        Vec3 target = new Vec3(waterSurfacePos.getX() + 0.5, waterSurfacePos.getY() + 0.9, waterSurfacePos.getZ() + 0.5);
        BlockHitResult hit = level.clip(new ClipContext(
                eye, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty()));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(waterSurfacePos);
    }

    /**
     * Picks a random standable, pathfindable {@code DOCK} spot from {@code snap} (at any height), falling back to a
     * random standable dock spot only if pathfinding cannot confirm reachability from the civilian's current distance.
     */
    @Nullable
    public static FishingSpot chooseRandomSpot(CivilianEntity civ, FisherySnapshot snap,
                                               Set<BlockPos> excludedDockBlocks,
                                               @Nullable BlockPos avoidDockPos) {
        if (snap.fishingSpots().isEmpty()) {
            return null;
        }
        List<FishingSpot> pool = new ArrayList<>(snap.fishingSpots().size());
        for (FishingSpot spot : snap.fishingSpots()) {
            if (!excludedDockBlocks.contains(spot.dockPos())) {
                pool.add(spot);
            }
        }
        if (pool.isEmpty()) {
            pool.addAll(snap.fishingSpots());
        }
        if (avoidDockPos != null && pool.size() > 1) {
            List<FishingSpot> withoutAvoid = new ArrayList<>(pool.size() - 1);
            for (FishingSpot spot : pool) {
                if (!spot.dockPos().equals(avoidDockPos)) {
                    withoutAvoid.add(spot);
                }
            }
            if (!withoutAvoid.isEmpty()) {
                pool = withoutAvoid;
            }
        }

        // Shuffle candidates randomly and pick the first standable dock block the civilian can actually pathfind to.
        Collections.shuffle(pool, new Random(civ.getRandom().nextLong()));
        int pathChecks = Math.min(pool.size(), 12);
        for (int i = 0; i < pathChecks; i++) {
            FishingSpot spot = pool.get(i);
            if (isStandingOnDockSpot(civ, spot) || canPathfindToSpot(civ, spot)) {
                return spot;
            }
        }
        return pool.get(0);
    }

    private static boolean canPathfindToSpot(CivilianEntity civ, FishingSpot spot) {
        Path path = civ.getNavigation().createPath(spot.standPos(), 0);
        return path != null && path.canReach();
    }

    /** True if {@code civ} is physically standing on top of {@code spot}'s {@code DOCK} block. */
    public static boolean isStandingOnDockSpot(CivilianEntity civ, FishingSpot spot) {
        double dx = civ.getX() - (spot.dockPos().getX() + 0.5);
        double dz = civ.getZ() - (spot.dockPos().getZ() + 0.5);
        double dy = Math.abs(civ.getY() - spot.standY());
        return (dx * dx + dz * dz) <= 0.45 * 0.45 && dy <= 0.65;
    }

    // ---- Shared Fisher Inventory & Storage Helpers ----

    public static boolean hasFishingRod(CivilianEntity civ) {
        return LocationResolver.carriesFishingRod(civ);
    }

    public static int countCarriedRods(CivilianEntity civ) {
        int count = 0;
        if (FishingItems.isFishingRod(civ.getMainHandItem())) {
            count++;
        }
        if (FishingItems.isFishingRod(civ.getOffhandItem())) {
            count++;
        }
        SimpleContainer inv = civ.inventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (FishingItems.isFishingRod(inv.getItem(i))) {
                count++;
            }
        }
        return count;
    }

    /**
     * Work fishers keep 1 fishing rod at end of shift if they enjoy {@link Activity#FISHING} as a hobby
     * (Bright, 2026-11-27); otherwise they stow all rods into shed storage alongside their catches.
     */
    public static boolean shouldKeepRodAtEndShift(CivilianEntity civ) {
        return civ.fulfilment().preferences().likesActivity(Activity.FISHING);
    }

    /**
     * Computes how many items of each type {@code civ} should deposit right now:
     * - During shift: all fishing catches (never personal cooked meals or carried fishing rod).
     * - End of shift: all fishing catches, plus fishing rods unless {@link #shouldKeepRodAtEndShift(CivilianEntity)}
     *   (in which case 1 fishing rod is retained for hobby fishing and any extra rods are stowed).
     */
    public static Map<Item, Integer> computeDumpableCounts(CivilianEntity civ, boolean endOfShift) {
        boolean keepOneRod = !endOfShift || shouldKeepRodAtEndShift(civ);
        Map<Item, Integer> counts = new LinkedHashMap<>();
        int rodsKept = 0;

        ItemStack main = civ.getMainHandItem();
        if (!main.isEmpty() && !civ.isUsingItem()) {
            if (FishingItems.isFishingRod(main)) {
                if (keepOneRod && rodsKept == 0) {
                    rodsKept = 1;
                } else if (endOfShift) {
                    counts.merge(main.getItem(), main.getCount(), Integer::sum);
                }
            } else if (FishingItems.isFishingCatch(main)) {
                counts.merge(main.getItem(), main.getCount(), Integer::sum);
            }
        }

        SimpleContainer inv = civ.inventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) {
                continue;
            }
            if (FishingItems.isFishingRod(s)) {
                if (keepOneRod && rodsKept == 0) {
                    rodsKept = 1;
                } else if (endOfShift) {
                    counts.merge(s.getItem(), s.getCount(), Integer::sum);
                }
            } else if (FishingItems.isFishingCatch(s)) {
                counts.merge(s.getItem(), s.getCount(), Integer::sum);
            }
        }
        return counts;
    }

    /** Finds the closest shed storage block that can accept at least 1 item from {@code dumpable}. */
    @Nullable
    public static BlockPos findDepositStorage(ServerLevel level, CivilianEntity civ, FisherySnapshot snap,
                                              Map<Item, Integer> dumpable) {
        if (dumpable.isEmpty() || snap.storageBlocks().isEmpty()) {
            return null;
        }
        BlockPos civPos = civ.blockPosition();
        List<BlockPos> sorted = new ArrayList<>(snap.storageBlocks());
        sorted.sort(Comparator.comparingDouble(p -> p.distSqr(civPos)));
        for (BlockPos pos : sorted) {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
            if (handler == null) {
                continue;
            }
            for (Item item : dumpable.keySet()) {
                if (TransferItemsAction.canInsertAny(handler, new ItemStack(item))) {
                    return pos;
                }
            }
        }
        return null;
    }

    /** Finds the closest shed storage block holding a fishing rod that fits into {@code civ}'s pockets. */
    @Nullable
    public static BlockPos findWithdrawRodStorage(ServerLevel level, CivilianEntity civ, FisherySnapshot snap) {
        if (snap.storageBlocks().isEmpty() || !snap.hasRodInShed()) {
            return null;
        }
        BlockPos civPos = civ.blockPosition();
        List<BlockPos> sorted = new ArrayList<>(snap.storageBlocks());
        sorted.sort(Comparator.comparingDouble(p -> p.distSqr(civPos)));
        for (BlockPos pos : sorted) {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
            if (handler == null) {
                continue;
            }
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack s = handler.getStackInSlot(slot);
                if (FishingItems.isFishingRod(s) && FarmWorkScanner.canFitAny(civ, s)) {
                    return pos;
                }
            }
        }
        return null;
    }

    /** True if any stray catch drop around the dock or shed cannot fit into pockets right now. */
    public static boolean hasUnpickableStrayDrops(CivilianEntity civ, FisherySnapshot snap) {
        for (ItemEntity item : snap.strayDrops()) {
            if (item.isAlive() && !item.getItem().isEmpty() && !FarmWorkScanner.canFitAny(civ, item.getItem())) {
                return true;
            }
        }
        return false;
    }
}
