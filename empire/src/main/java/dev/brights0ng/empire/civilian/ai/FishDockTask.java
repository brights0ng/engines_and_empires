// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.FisherUtility;
import net.minecraft.world.phys.Vec3;

/**
 * Level-3 primary Fisher task: walks onto a valid {@code DOCK} spot facing open {@code WATERS}, equips a fishing rod,
 * and casts repeatedly via {@link FishAction} until pockets fill/overflow, the rod breaks, an escaped fish flops onto
 * the dock, or the shift ends.
 */
public final class FishDockTask implements CivilianTask {

    private static final double SPOT_ARRIVAL_REACH = 1.6;

    private final FishWorkScanner scanner;
    @Nullable
    private FishWorkScanner.FishingSpot currentSpot;
    @Nullable
    private CivilianAction currentAction;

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
        currentSpot = null;
        currentAction = null;
        beginFishing(ctx);
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (currentAction == null) {
            return beginFishing(ctx) ? CivilianAction.Status.RUNNING : CivilianAction.Status.FAILED;
        }
        CivilianAction.Status status = currentAction.tick(ctx);
        if (status != CivilianAction.Status.RUNNING) {
            CivilianAction finished = currentAction;
            finished.stop(ctx);
            currentAction = null;

            if (finished instanceof MoveToAction) {
                if (status != CivilianAction.Status.SUCCEEDED || currentSpot == null) {
                    currentSpot = null;
                    return CivilianAction.Status.FAILED;
                }
                startCast(ctx, currentSpot);
                return CivilianAction.Status.RUNNING;
            }

            if (finished instanceof FishAction fishAction) {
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
        currentSpot = null;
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
        FishWorkScanner.FishingSpot spot = FishWorkScanner.chooseBestSpot(civ, snap);
        if (spot == null) {
            return false;
        }
        currentSpot = spot;
        if (!spot.standPos().closerToCenterThan(civ.position(), SPOT_ARRIVAL_REACH)) {
            currentAction = new MoveToAction(spot.standPos(), SPOT_ARRIVAL_REACH, null, null);
            currentAction.start(ctx);
        } else {
            startCast(ctx, spot);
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
