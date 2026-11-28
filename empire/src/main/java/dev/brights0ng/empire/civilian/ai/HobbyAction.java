// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.region.FisheryRegionScanner;
import dev.brights0ng.empire.rules.BlockKeys;
import dev.brights0ng.empire.rules.CivilianPreferences.Activity;
import dev.brights0ng.empire.rules.RegionRules;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Level-4 hobby primitive covering all four v1 activities ({@code FISHING}, {@code READING}, {@code RELAX_AT_HOME},
 * {@code WALK}). Credits live liked-hobby ticks to {@link dev.brights0ng.empire.rules.CivilianFulfilment} and updates
 * last-performed hobby day for staleness ordering.
 *
 * <p>{@code FISHING} shares the exact {@link FishAction} / {@link CivilianFishingHook} / {@link ChaseEscapedFishAction}
 * pipeline as {@link dev.brights0ng.empire.rules.Occupation#FISHER} work, except it requires no {@code FISHERY}
 * workplace, yields no treasure drops, and only runs when the citizen carries a fishing rod (Bright, 2026-11-27).
 */
public final class HobbyAction implements CivilianAction {

    private static final int CYCLE_TICKS = 60;
    private static final double WAYPOINT_REACH = 2.0;
    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};

    private final Activity activity;
    private final LocationResolver locations;
    @Nullable
    private BlockPos focusTarget;
    @Nullable
    private MoveToAction walkStep;
    @Nullable
    private FishAction fishAction;
    @Nullable
    private ChaseEscapedFishAction chaseAction;
    @Nullable
    private PickupItemAction pickupAction;
    private int cycleTicks;
    private int activeTicks;
    private boolean recordedDay;

    public HobbyAction(Activity activity, LocationResolver locations, @Nullable BlockPos focusTarget) {
        this.activity = activity;
        this.locations = locations;
        this.focusTarget = focusTarget != null ? focusTarget.immutable() : null;
    }

    public int activeTicks() {
        return activeTicks;
    }

    @Override
    public String name() {
        if (activity == Activity.FISHING) {
            if (chaseAction != null) {
                return "hobby_fishing(chase)";
            }
            if (pickupAction != null) {
                return "hobby_fishing(pickup)";
            }
            if (fishAction != null) {
                return fishAction.name();
            }
        }
        return "hobby_" + activity.id();
    }

    @Override
    public void start(AiContext ctx) {
        cycleTicks = 0;
        activeTicks = 0;
        recordedDay = false;
        walkStep = null;
        fishAction = null;
        chaseAction = null;
        pickupAction = null;
        if (activity == Activity.FISHING) {
            startHobbyFishCast(ctx);
        } else if (activity == Activity.WALK) {
            startNextWalkWaypoint(ctx);
        }
    }

    @Override
    public Status tick(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        activeTicks++;

        if (activity == Activity.FISHING) {
            return tickHobbyFishing(ctx);
        }

        cycleTicks++;
        // Credit Enjoyment hobby time while actively performing a liked hobby
        if (civ.fulfilment().preferences().likesActivity(activity)) {
            civ.fulfilment().recordLikedHobbyTicks(1L);
        }
        if (!recordedDay) {
            civ.schedule().recordHobbyPerformed(activity, ctx.scheduleDay());
            recordedDay = true;
        }

        switch (activity) {
            case READING -> {
                // Quietly look slightly down/forward as if reading
                double lookX = civ.getX() + Math.cos(Math.toRadians(civ.getYRot() + 90.0)) * 2.0;
                double lookZ = civ.getZ() + Math.sin(Math.toRadians(civ.getYRot() + 90.0)) * 2.0;
                civ.getLookControl().setLookAt(lookX, civ.getEyeY() - 0.5, lookZ, 15.0F, 15.0F);
            }
            case RELAX_AT_HOME -> {
                if (cycleTicks % CYCLE_TICKS == 0) {
                    double angle = civ.getRandom().nextDouble() * Math.PI * 2.0;
                    civ.getLookControl().setLookAt(
                            civ.getX() + Math.cos(angle) * 4.0, civ.getEyeY(), civ.getZ() + Math.sin(angle) * 4.0, 15.0F, 15.0F);
                }
            }
            case WALK -> {
                if (walkStep == null) {
                    startNextWalkWaypoint(ctx);
                }
                if (walkStep != null) {
                    Status s = walkStep.tick(ctx);
                    if (s != Status.RUNNING) {
                        walkStep.stop(ctx);
                        walkStep = null;
                        return Status.SUCCEEDED;
                    }
                }
                return Status.RUNNING;
            }
            case FISHING -> {
            }
        }

        if (cycleTicks >= CYCLE_TICKS) {
            return Status.SUCCEEDED;
        }
        return Status.RUNNING;
    }

    private Status tickHobbyFishing(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        if (chaseAction != null) {
            creditHobbyTick(ctx);
            Status s = chaseAction.tick(ctx);
            if (s != Status.RUNNING) {
                chaseAction.stop(ctx);
                chaseAction = null;
                // Sweep up the killed fish drop if nearby and pockets have space.
                ItemEntity drop = findNearbyCatchDrop(ctx);
                if (drop != null) {
                    pickupAction = new PickupItemAction(drop);
                    pickupAction.start(ctx);
                    return Status.RUNNING;
                }
                return Status.SUCCEEDED;
            }
            return Status.RUNNING;
        }

        if (pickupAction != null) {
            creditHobbyTick(ctx);
            Status s = pickupAction.tick(ctx);
            if (s != Status.RUNNING) {
                pickupAction.stop(ctx);
                pickupAction = null;
                return Status.SUCCEEDED;
            }
            return Status.RUNNING;
        }

        if (fishAction == null) {
            if (!startHobbyFishCast(ctx)) {
                return Status.FAILED;
            }
        }
        Status s = fishAction.tick(ctx);
        if (s != Status.RUNNING) {
            Mob escaped = fishAction.escapedFish();
            fishAction.stop(ctx);
            fishAction = null;
            if (escaped != null && escaped.isAlive()) {
                chaseAction = new ChaseEscapedFishAction(escaped, false);
                chaseAction.start(ctx);
                return Status.RUNNING;
            }
            return s;
        }
        return Status.RUNNING;
    }

    private void creditHobbyTick(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        if (civ.fulfilment().preferences().likesActivity(Activity.FISHING)) {
            civ.fulfilment().recordLikedHobbyTicks(1L);
        }
        if (!recordedDay) {
            civ.schedule().recordHobbyPerformed(Activity.FISHING, ctx.scheduleDay());
            recordedDay = true;
        }
    }

    private boolean startHobbyFishCast(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        if (!LocationResolver.carriesFishingRod(civ)) {
            return false;
        }
        ServerLevel level = ctx.level();
        BlockPos water = LocationResolver.adjacentWater(level, civ.blockPosition());
        if (water == null && focusTarget != null) {
            water = LocationResolver.adjacentWater(level, focusTarget);
        }
        if (water == null) {
            return false;
        }
        // Resolve the actual water block (adjacentWater may return shore-level air above water.below()).
        if (!FisheryRegionScanner.isOpenWaterCandidate(level, water, level.getBlockState(water))
                && FisheryRegionScanner.isOpenWaterCandidate(level, water.below(), level.getBlockState(water.below()))) {
            water = water.below();
        }
        LocalWaterInfo info = scanLocalHobbyWater(level, civ.blockPosition(), water);
        BlockPos targetWater = info.castTarget() != null ? info.castTarget() : water;
        focusTarget = targetWater;
        Vec3 surface = new Vec3(targetWater.getX() + 0.5, targetWater.getY() + 0.85, targetWater.getZ() + 0.5);
        fishAction = new FishAction(surface, Math.max(RegionRules.FISHERY_WATERS_MIN_BLOCKS, info.waterCount()), false);
        fishAction.start(ctx);
        return true;
    }

    private record LocalWaterInfo(int waterCount, @Nullable BlockPos castTarget) {
    }

    /** Counts connected open-sky water around {@code seedWater} (capped at 100) and picks an open surface cast block. */
    private static LocalWaterInfo scanLocalHobbyWater(ServerLevel level, BlockPos standPos, BlockPos seedWater) {
        Set<Long> visited = new HashSet<>();
        ArrayDeque<Long> queue = new ArrayDeque<>();
        long seedKey = seedWater.asLong();
        visited.add(seedKey);
        queue.add(seedKey);

        BlockPos bestTarget = null;
        double bestScore = Double.MAX_VALUE;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos above = new BlockPos.MutableBlockPos();
        int cap = RegionRules.FISHERY_WATERS_FULL_RATE_BLOCKS;
        int maxDistSq = RegionRules.FISHERY_WATERS_RADIUS * RegionRules.FISHERY_WATERS_RADIUS;

        while (!queue.isEmpty() && visited.size() < cap) {
            long key = queue.poll();
            int x = BlockKeys.getX(key);
            int y = BlockKeys.getY(key);
            int z = BlockKeys.getZ(key);
            cursor.set(x, y, z);
            above.set(x, y + 1, z);
            if (level.hasChunkAt(cursor) && level.getBlockState(above).isAir()) {
                double dx = x - standPos.getX();
                double dz = z - standPos.getZ();
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist >= 1.5 && dist <= 7.5) {
                    double score = Math.abs(dist - 4.0);
                    if (bestTarget == null || score < bestScore) {
                        bestTarget = cursor.immutable();
                        bestScore = score;
                    }
                }
            }
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i];
                int ny = y + DY[i];
                int nz = z + DZ[i];
                long nKey = BlockKeys.pack(nx, ny, nz);
                if (visited.contains(nKey)) {
                    continue;
                }
                int sdx = nx - seedWater.getX();
                int sdy = ny - seedWater.getY();
                int sdz = nz - seedWater.getZ();
                if (sdx * sdx + sdy * sdy + sdz * sdz > maxDistSq) {
                    continue;
                }
                cursor.set(nx, ny, nz);
                if (!level.hasChunkAt(cursor)) {
                    continue;
                }
                if (!FisheryRegionScanner.isOpenWaterCandidate(level, cursor, level.getBlockState(cursor))) {
                    continue;
                }
                if (!FisheryRegionScanner.hasWatersSkyAccess(level, nx, ny, nz, LongSets.EMPTY_SET)) {
                    continue;
                }
                visited.add(nKey);
                queue.add(nKey);
                if (visited.size() >= cap) {
                    break;
                }
            }
        }
        return new LocalWaterInfo(visited.size(), bestTarget);
    }

    @Nullable
    private static ItemEntity findNearbyCatchDrop(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        AABB box = civ.getBoundingBox().inflate(5.0, 2.0, 5.0);
        ItemEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ItemEntity item : ctx.level().getEntitiesOfClass(ItemEntity.class, box)) {
            if (item.isAlive() && !item.getItem().isEmpty()
                    && FishingItems.isFishingCatch(item.getItem())
                    && FarmWorkScanner.canFitAny(civ, item.getItem())) {
                double d2 = civ.distanceToSqr(item);
                if (best == null || d2 < bestDistSq) {
                    best = item;
                    bestDistSq = d2;
                }
            }
        }
        return best;
    }

    @Override
    public void stop(AiContext ctx) {
        if (walkStep != null) {
            walkStep.stop(ctx);
            walkStep = null;
        }
        if (fishAction != null) {
            fishAction.stop(ctx);
            fishAction = null;
        }
        if (chaseAction != null) {
            chaseAction.stop(ctx);
            chaseAction = null;
        }
        if (pickupAction != null) {
            pickupAction.stop(ctx);
            pickupAction = null;
        }
    }

    @Override
    public boolean canYieldCleanly() {
        if (activity == Activity.FISHING) {
            return fishAction == null || fishAction.canYieldCleanly();
        }
        return activity == Activity.WALK ? walkStep == null : cycleTicks >= 20;
    }

    private void startNextWalkWaypoint(AiContext ctx) {
        int angle = ctx.civilian().getRandom().nextInt(360);
        BlockPos dest = locations.resolveWalkSpot(ctx, angle);
        if (dest != null) {
            walkStep = new MoveToAction(dest, WAYPOINT_REACH, MoveToAction.DEFAULT_WALK_SPEED * 0.85,
                    null, null, 300);
            walkStep.start(ctx);
        }
    }
}
