// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.FisherUtility;
import net.minecraft.core.BlockPos;

/**
 * Level-3 Fisher chore task: withdraws a fishing rod from {@code FISHERY} {@code SHED} storage when the fisher is not
 * carrying one and has valid dock/waters spots to fish.
 */
public final class FisherFetchRodTask implements CivilianTask {

    private final FishWorkScanner scanner;
    @Nullable
    private BlockPos targetStorage;
    @Nullable
    private CivilianAction currentAction;

    public FisherFetchRodTask(FishWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "fisher_fetch_rod";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        FishWorkScanner.FisherySnapshot snap = scanner.scan(ctx);
        if (!snap.valid() || !snap.hasFishingSpots()) {
            return false;
        }
        CivilianEntity civ = ctx.civilian();
        if (FishWorkScanner.hasFishingRod(civ)) {
            return false;
        }
        return FishWorkScanner.findWithdrawRodStorage(ctx.level(), civ, snap) != null;
    }

    @Override
    public double baseWeight() {
        return FisherUtility.BASE_FETCH_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        return FisherUtility.fetchUrgency(isEligible(ctx));
    }

    @Override
    public MomentumPolicy momentumPolicy() {
        return MomentumPolicy.PRESERVE;
    }

    @Override
    public void start(AiContext ctx) {
        targetStorage = null;
        currentAction = null;
        beginFetch(ctx);
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (currentAction == null) {
            return beginFetch(ctx) ? CivilianAction.Status.RUNNING : CivilianAction.Status.SUCCEEDED;
        }
        CivilianAction.Status status = currentAction.tick(ctx);
        if (status != CivilianAction.Status.RUNNING) {
            currentAction.stop(ctx);
            boolean wasMove = currentAction instanceof MoveToAction;
            currentAction = null;
            if (wasMove) {
                if (status != CivilianAction.Status.SUCCEEDED || targetStorage == null) {
                    return CivilianAction.Status.FAILED;
                }
                if (FishWorkScanner.hasFishingRod(ctx.civilian())) {
                    return CivilianAction.Status.SUCCEEDED;
                }
                currentAction = createWithdrawRodAction(targetStorage);
                currentAction.start(ctx);
                return CivilianAction.Status.RUNNING;
            }
            scanner.invalidate();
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
        targetStorage = null;
    }

    @Override
    public boolean canYieldCleanly() {
        return currentAction == null || currentAction.canYieldCleanly();
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "fisher_fetch_rod";
    }

    private boolean beginFetch(AiContext ctx) {
        FishWorkScanner.FisherySnapshot snap = scanner.scan(ctx);
        if (!snap.valid() || !snap.hasFishingSpots()) {
            return false;
        }
        CivilianEntity civ = ctx.civilian();
        if (FishWorkScanner.hasFishingRod(civ)) {
            return false;
        }
        BlockPos storage = FishWorkScanner.findWithdrawRodStorage(ctx.level(), civ, snap);
        if (storage == null) {
            return false;
        }
        targetStorage = storage;
        double reach = FarmWorkScanner.workReach(civ);
        if (!storage.closerToCenterThan(civ.position(), reach)) {
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), storage, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            currentAction = createWithdrawRodAction(storage);
        }
        currentAction.start(ctx);
        return true;
    }

    private static TransferItemsAction createWithdrawRodAction(BlockPos storage) {
        boolean[] stillNeedsRod = {true};
        return new TransferItemsAction(
                storage,
                TransferItemsAction.Mode.WITHDRAW,
                stack -> {
                    if (stillNeedsRod[0] && FishingItems.isFishingRod(stack)) {
                        stillNeedsRod[0] = false;
                        return 1;
                    }
                    return 0;
                },
                FisherUtility.TRANSFER_BASE_TICKS
        );
    }
}
