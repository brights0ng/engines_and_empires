// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.Map;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.ChefUtility;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;

/**
 * Level-3 end-of-shift Chef task: stows produced dishes, charred scrap, leftover raw ingredients, fuel, and coolants
 * back into coolers / cold cookhouse storage before leaving the {@code WORK} slot (leaving personal lunch meals alone).
 */
public final class ChefEndShiftStoreTask implements CivilianTask {

    private final ChefWorkScanner scanner;
    @Nullable
    private BlockPos targetStorage;
    @Nullable
    private CivilianAction currentAction;

    public ChefEndShiftStoreTask(ChefWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "chef_end_shift_store";
    }

    @Override
    public boolean isEndShiftTask() {
        return true;
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return false;
        }
        Map<Item, Integer> stow = scanner.computeEndShiftStowCounts(ctx.level(), ctx.civilian());
        return ChefWorkScanner.findColdestDepositStorage(ctx.level(), snap, stow) != null;
    }

    @Override
    public double baseWeight() {
        return ChefUtility.BASE_END_SHIFT_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        return 1.0;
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
                Map<Item, Integer> stow = scanner.computeEndShiftStowCounts(ctx.level(), ctx.civilian());
                if (stow.isEmpty()) {
                    return CivilianAction.Status.SUCCEEDED;
                }
                currentAction = ChefStorageAction.depositItems(scanner, targetStorage, stow);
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
        EquipAction.stowMainHand(ctx.civilian());
    }

    @Override
    public boolean canYieldCleanly() {
        return currentAction == null || currentAction.canYieldCleanly();
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "chef_end_shift_store";
    }

    private boolean beginNextDeposit(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return false;
        }
        CivilianEntity civ = ctx.civilian();
        Map<Item, Integer> stow = scanner.computeEndShiftStowCounts(ctx.level(), civ);
        BlockPos storage = ChefWorkScanner.findColdestDepositStorage(ctx.level(), snap, stow);
        if (storage == null) {
            return false;
        }
        targetStorage = storage;
        double reach = FarmWorkScanner.workReach(civ);
        if (!storage.closerToCenterThan(civ.position(), reach)) {
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), storage, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            currentAction = ChefStorageAction.depositItems(scanner, storage, stow);
        }
        currentAction.start(ctx);
        return true;
    }
}
