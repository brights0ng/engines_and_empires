// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianBeds;
import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.data.EmpireRecord;
import dev.brights0ng.empire.data.RegionRecord;
import dev.brights0ng.empire.data.WorkAssignment;
import dev.brights0ng.empire.region.FisheryRegionScanner;
import dev.brights0ng.empire.rules.BlockKeys;
import dev.brights0ng.empire.rules.CivilianPreferences.Activity;
import dev.brights0ng.empire.rules.Occupation;
import dev.brights0ng.empire.rules.RegionRules;
import dev.brights0ng.empire.rules.RegionType;
import it.unimi.dsi.fastutil.longs.LongIterator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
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

    public record FishingSpot(BlockPos standPos, BlockPos waterSurfacePos, int watersBlockCount, int dockRoomIndex) {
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

                BlockPos standPos = new BlockPos(x, y + 1, z);
                if (!seenStandSpots.add(standPos.asLong())) {
                    continue;
                }
                if (!level.hasChunkAt(standPos) || !CivilianBeds.isStandable(level, standPos)) {
                    continue;
                }
                SurfaceWater bestWater = pickBestCastTarget(standPos, surfaceWaters);
                if (bestWater != null) {
                    fishingSpots.add(new FishingSpot(standPos, bestWater.pos(), bestWater.watersBlockCount(), roomIndex));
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

    /** Picks a clear surface water target near {@code standPos}, preferring ~3–6 blocks out and largest waters room. */
    @Nullable
    private static SurfaceWater pickBestCastTarget(BlockPos standPos, List<SurfaceWater> surfaceWaters) {
        if (surfaceWaters.isEmpty()) {
            return null;
        }
        SurfaceWater best = null;
        double bestScore = Double.MAX_VALUE;
        for (SurfaceWater sw : surfaceWaters) {
            double dx = sw.pos().getX() - standPos.getX();
            double dy = sw.pos().getY() - standPos.getY();
            double dz = sw.pos().getZ() - standPos.getZ();
            if (dy > 1.5 || dy < -6.5) {
                continue;
            }
            double horizSq = dx * dx + dz * dz;
            if (horizSq < MIN_CAST_DIST_SQ || horizSq > MAX_CAST_DIST_SQ) {
                continue;
            }
            double dist = Math.sqrt(horizSq);
            double score = Math.abs(dist - IDEAL_CAST_DIST) + Math.abs(dy + 1.0) * 0.5;
            if (best == null || score < bestScore) {
                best = sw;
                bestScore = score;
            }
        }
        if (best != null) {
            return best;
        }
        // Fallback: allow immediate adjacent water block if pond is very tight.
        for (SurfaceWater sw : surfaceWaters) {
            double d2 = sw.pos().distSqr(standPos);
            if (d2 <= MAX_CAST_DIST_SQ && (best == null || d2 < bestScore)) {
                best = sw;
                bestScore = d2;
            }
        }
        return best;
    }

    /**
     * Picks a standable fishing spot from {@code snap}, preferring spots closer to the water edge (shorter cast
     * distance to open surface water) and closer to the fisher.
     */
    @Nullable
    public static FishingSpot chooseBestSpot(CivilianEntity civ, FisherySnapshot snap) {
        if (snap.fishingSpots().isEmpty()) {
            return null;
        }
        BlockPos civPos = civ.blockPosition();
        FishingSpot best = null;
        double bestScore = Double.MAX_VALUE;
        for (FishingSpot spot : snap.fishingSpots()) {
            double walkDist = Math.sqrt(spot.standPos().distSqr(civPos));
            double castDist = Math.sqrt(spot.standPos().distSqr(spot.waterSurfacePos()));
            // Prefer spots right along the dock edge facing open water while still factoring in walk distance.
            double score = castDist * 2.0 + walkDist * 0.5
                    - Math.min(RegionRules.FISHERY_WATERS_FULL_RATE_BLOCKS, spot.watersBlockCount()) * 0.05;
            if (best == null || score < bestScore) {
                best = spot;
                bestScore = score;
            }
        }
        return best;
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
