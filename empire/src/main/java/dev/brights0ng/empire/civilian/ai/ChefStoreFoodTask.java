// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.Map;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.ChefUtility;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;

/**
 * Level-3 Chef task: stores cooked dishes and charred scrap into valid cooling blocks (Ice Chests / Cold Sweat
 * Iceboxes) first, then lowest-temperature chests/barrels/vaults when coolers are full (Bright, 2026-11-28).
 */
public final class ChefStoreFoodTask implements CivilianTask {

    private final ChefWorkScanner scanner;
    @Nullable
    private BlockPos targetStorage;
    @Nullable
    private CivilianAction currentAction;

    public ChefStoreFoodTask(ChefWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "chef_store_food";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return false;
        }
        Map<Item, Integer> outputs = scanner.computeOutputsToStore(ctx.civilian());
        if (outputs.isEmpty()) {
            return false;
        }
        return ChefWorkScanner.findColdestDepositStorage(ctx.level(), snap, outputs) != null;
    }

    @Override
    public double baseWeight() {
        return ChefUtility.BASE_STORE_FOOD_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        boolean hasWork = snap.bestCookingPlan() != null || snap.bestCraftingPlan() != null;
        return ChefUtility.storeFoodUrgency(ChefWorkScanner.pocketFillFraction(ctx.civilian()), true, hasWork);
    }

    @Override
    public MomentumPolicy momentumPolicy() {
        return MomentumPolicy.PRESERVE;
    }

    @Override
    public void start(AiContext ctx) {
        targetStorage = null;
        currentAction = null;
        beginNextDeposit(ctx);
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (currentAction == null) {
            if (!beginNextDeposit(ctx)) {
                return CivilianAction.Status.SUCCEEDED;
            }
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
                Map<Item, Integer> outputs = scanner.computeOutputsToStore(ctx.civilian());
                if (outputs.isEmpty()) {
                    return CivilianAction.Status.SUCCEEDED;
                }
                currentAction = ChefStorageAction.depositItems(scanner, targetStorage, outputs);
                currentAction.start(ctx);
                return CivilianAction.Status.RUNNING;
            }
            scanner.invalidate();
            if (status == CivilianAction.Status.SUCCEEDED && beginNextDeposit(ctx)) {
                return CivilianAction.Status.RUNNING;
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
        targetStorage = null;
    }

    @Override
    public boolean canYieldCleanly() {
        return currentAction == null || currentAction.canYieldCleanly();
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "chef_store_food";
    }

    private boolean beginNextDeposit(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return false;
        }
        CivilianEntity civ = ctx.civilian();
        Map<Item, Integer> outputs = scanner.computeOutputsToStore(civ);
        BlockPos storage = ChefWorkScanner.findColdestDepositStorage(ctx.level(), snap, outputs);
        if (storage == null) {
            return false;
        }
        targetStorage = storage;
        double reach = FarmWorkScanner.workReach(civ);
        if (!storage.closerToCenterThan(civ.position(), reach)) {
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), storage, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            currentAction = ChefStorageAction.depositItems(scanner, storage, outputs);
        }
        currentAction.start(ctx);
        return true;
    }
}
