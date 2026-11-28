// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.HashSet;
import java.util.Set;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.FisherUtility;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * Level-3 primary Fisher task: picks a random standable, pathfindable {@code DOCK} block, walks squarely onto it,
 * faces out towards the {@code WATERS}, equips a fishing rod, and casts via {@link FishAction} until pockets
 * fill/overflow, the rod breaks, an escaped fish flops onto the dock, or the shift ends.
 */
public final class FishDockTask implements CivilianTask {

    private static final double EXACT_DOCK_TOLERANCE = 0.35;
    private static final int SPOT_MOVE_TIMEOUT_TICKS = 240;
    private static final int SPOT_STUCK_ABORT_TICKS = 80;
    private static final int MIN_CASTS_PER_SPOT = 2;
    private static final int MAX_CASTS_PER_SPOT = 4;

    private final FishWorkScanner scanner;
    private final Set<BlockPos> unreachableDockBlocks = new HashSet<>();
    private long lastFisheryRevision = Long.MIN_VALUE;
    @Nullable
    private FishWorkScanner.FishingSpot currentSpot;
    @Nullable
    private CivilianAction currentAction;
    private int castsRemainingAtSpot;

    public FishDockTask(FishWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "fisher_fish_dock";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        if (!FishWorkScanner.hasFishingRod(civ)) {
            return false;
        }
        if (scanner.isInventoryOverflowed(civ) || !FarmWorkScanner.hasEmptyPocketSlot(civ)) {
            // If pockets are completely full and storage can take catches, yield to dump first.
            FishWorkScanner.FisherySnapshot snap = scanner.scan(ctx);
            if (!snap.valid() || !snap.hasFishingSpots()) {
                return false;
            }
            var dumpable = FishWorkScanner.computeDumpableCounts(civ, false);
            if (FishWorkScanner.findDepositStorage(ctx.level(), civ, snap, dumpable) != null) {
                return false;
            }
        }
        FishWorkScanner.FisherySnapshot snap = scanner.scan(ctx);
        return snap.valid() && snap.hasFishingSpots();
    }

    @Override
    public double baseWeight() {
        return FisherUtility.BASE_FISH_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        return FisherUtility.fishUrgency(isEligible(ctx));
    }

    @Override
    public MomentumPolicy momentumPolicy() {
        return MomentumPolicy.SET;
    }

    @Override
    public void start(AiContext ctx) {
        currentAction = null;
        beginFishing(ctx);
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (currentAction == null) {
            return beginFishing(ctx) ? CivilianAction.Status.RUNNING : CivilianAction.Status.FAILED;
        }
        CivilianAction.Status status = currentAction.tick(ctx);
        if (status == CivilianAction.Status.RUNNING
                && currentAction instanceof MoveToAction move
                && move.stuckTicks() >= SPOT_STUCK_ABORT_TICKS) {
            status = CivilianAction.Status.FAILED;
        }
        if (status != CivilianAction.Status.RUNNING) {
            CivilianAction finished = currentAction;
            finished.stop(ctx);
            currentAction = null;

            if (finished instanceof MoveToAction) {
                if (status != CivilianAction.Status.SUCCEEDED || currentSpot == null
                        || !FishWorkScanner.isStandingOnDockSpot(ctx.civilian(), currentSpot)) {
                    if (currentSpot != null) {
                        unreachableDockBlocks.add(currentSpot.dockPos());
                    }
                    currentSpot = null;
                    castsRemainingAtSpot = 0;
                    return CivilianAction.Status.FAILED;
                }
                startCast(ctx, currentSpot);
                return CivilianAction.Status.RUNNING;
            }

            if (finished instanceof FishAction fishAction) {
                castsRemainingAtSpot = Math.max(0, castsRemainingAtSpot - 1);
                if (fishAction.droppedOverflow()) {
                    scanner.flagInventoryOverflow();
                    scanner.invalidate();
                    return CivilianAction.Status.SUCCEEDED;
                }
                if (fishAction.escapedFish() != null) {
                    scanner.trackEscapedFish(fishAction.escapedFish());
                    scanner.invalidate();
                    return CivilianAction.Status.SUCCEEDED;
                }
                // Re-evaluate at catch completion boundary so full pockets / broken rod / stray drops get handled.
                scanner.invalidate();
                return status;
            }
            return status;
        }
        return CivilianAction.Status.RUNNING;
    }

    @Override
    public void stop(AiContext ctx) {
        if (currentAction != null) {
            currentAction.stop(ctx);
            currentAction = null;
        }
    }

    @Override
    public boolean canYieldCleanly() {
        return currentAction == null || currentAction.canYieldCleanly();
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "fish_dock";
    }

    private boolean beginFishing(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        if (!FishWorkScanner.hasFishingRod(civ)) {
            return false;
        }
        FishWorkScanner.FisherySnapshot snap = scanner.scan(ctx);
        if (!snap.valid() || !snap.hasFishingSpots()) {
            return false;
        }
        long revision = snap.fishery().revision();
        if (revision != lastFisheryRevision) {
            unreachableDockBlocks.clear();
            lastFisheryRevision = revision;
        }

        // Reuse the current spot for consecutive casts only while still standing squarely on that same dock block.
        FishWorkScanner.FishingSpot activeSpot = null;
        if (currentSpot != null && castsRemainingAtSpot > 0
                && FishWorkScanner.isStandingOnDockSpot(civ, currentSpot)) {
            for (FishWorkScanner.FishingSpot candidate : snap.fishingSpots()) {
                if (candidate.dockPos().equals(currentSpot.dockPos())) {
                    activeSpot = candidate;
                    break;
                }
            }
        }
        if (activeSpot == null) {
            BlockPos previousDock = currentSpot != null ? currentSpot.dockPos() : null;
            if (unreachableDockBlocks.size() >= snap.fishingSpots().size()) {
                unreachableDockBlocks.clear();
            }
            activeSpot = FishWorkScanner.chooseRandomSpot(civ, snap, unreachableDockBlocks, previousDock);
            if (activeSpot == null) {
                return false;
            }
            castsRemainingAtSpot = MIN_CASTS_PER_SPOT
                    + civ.getRandom().nextInt(MAX_CASTS_PER_SPOT - MIN_CASTS_PER_SPOT + 1);
        }

        currentSpot = activeSpot;
        if (!FishWorkScanner.isStandingOnDockSpot(civ, activeSpot)) {
            currentAction = MoveToAction.exactStand(
                    activeSpot.standPos(), activeSpot.standY(), EXACT_DOCK_TOLERANCE, SPOT_MOVE_TIMEOUT_TICKS);
            currentAction.start(ctx);
        } else {
            startCast(ctx, activeSpot);
        }
        return true;
    }

    private void startCast(AiContext ctx, FishWorkScanner.FishingSpot spot) {
        Vec3 waterSurface = new Vec3(
                spot.waterSurfacePos().getX() + 0.5,
                spot.waterSurfacePos().getY() + 0.85,
                spot.waterSurfacePos().getZ() + 0.5);
        currentAction = new FishAction(waterSurface, spot.watersBlockCount(), true);
        currentAction.start(ctx);
    }
}
