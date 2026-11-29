// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.ChefUtility;
import net.minecraft.world.entity.item.ItemEntity;

/**
 * Level-3 Chef task: sweeps up stray dropped items inside the cookhouse (such as Logistics fumble spills).
 */
public final class ChefPickupDropsTask implements CivilianTask {

    private final ChefWorkScanner scanner;
    @Nullable
    private ItemEntity targetDrop;
    @Nullable
    private CivilianAction currentAction;

    public ChefPickupDropsTask(ChefWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "chef_pickup_drops";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid() || snap.strayDrops().isEmpty()) {
            return false;
        }
        CivilianEntity civ = ctx.civilian();
        for (ItemEntity item : snap.strayDrops()) {
            if (item.isAlive() && TransferItemsAction.availableSpaceFor(civ.inventory(), item.getItem()) > 0) {
                return true;
            }
        }
        return false;
    }

    @Override
    public double baseWeight() {
        return ChefUtility.BASE_PICKUP_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        return ChefUtility.pickupUrgency(snap.strayDrops().size());
    }

    @Override
    public MomentumPolicy momentumPolicy() {
        return MomentumPolicy.PRESERVE;
    }

    @Override
    public void start(AiContext ctx) {
        targetDrop = null;
        currentAction = null;
        beginNext(ctx);
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (currentAction == null) {
            if (!beginNext(ctx)) {
                return CivilianAction.Status.SUCCEEDED;
            }
        }
        CivilianAction.Status status = currentAction.tick(ctx);
        if (status != CivilianAction.Status.RUNNING) {
            currentAction.stop(ctx);
            boolean wasMove = currentAction instanceof MoveToAction;
            currentAction = null;
            if (wasMove) {
                if (status != CivilianAction.Status.SUCCEEDED || targetDrop == null || !targetDrop.isAlive()) {
                    return CivilianAction.Status.FAILED;
                }
                currentAction = new PickupItemAction(targetDrop);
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
        targetDrop = null;
    }

    @Override
    public boolean canYieldCleanly() {
        return currentAction == null || currentAction.canYieldCleanly();
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "chef_pickup_drops";
    }

    private boolean beginNext(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return false;
        }
        CivilianEntity civ = ctx.civilian();
        ItemEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ItemEntity item : snap.strayDrops()) {
            if (!item.isAlive() || TransferItemsAction.availableSpaceFor(civ.inventory(), item.getItem()) <= 0) {
                continue;
            }
            double d2 = item.distanceToSqr(civ);
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                best = item;
            }
        }
        if (best == null) {
            return false;
        }
        targetDrop = best;
        if (best.distanceToSqr(civ) > 4.0) {
            currentAction = new MoveToAction(best.blockPosition(), 1.8, null, null);
        } else {
            currentAction = new PickupItemAction(best);
        }
        currentAction.start(ctx);
        return true;
    }
}
