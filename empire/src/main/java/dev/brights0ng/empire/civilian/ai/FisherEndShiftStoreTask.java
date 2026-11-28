// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.HashMap;
import java.util.Map;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.FisherUtility;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;

/**
 * Level-3 end-of-shift Fisher task: stows all fishing catches (and fishing rods unless the fisher enjoys hobby
 * fishing, in which case 1 fishing rod is kept in pockets; Bright, 2026-11-27) into {@code FISHERY} {@code SHED}
 * storage before leaving the {@code WORK} slot. Personal cooked meals stay in pockets.
 */
public final class FisherEndShiftStoreTask implements CivilianTask {

    private final FishWorkScanner scanner;
    @Nullable
    private BlockPos targetStorage;
    @Nullable
    private CivilianAction currentAction;

    public FisherEndShiftStoreTask(FishWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "fisher_end_shift_store";
    }

    @Override
    public boolean isEndShiftTask() {
        return true;
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        FishWorkScanner.FisherySnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return false;
        }
        Map<Item, Integer> workItems = FishWorkScanner.computeDumpableCounts(ctx.civilian(), true);
        return FishWorkScanner.findDepositStorage(ctx.level(), ctx.civilian(), snap, workItems) != null;
    }

    @Override
    public double baseWeight() {
        return FisherUtility.BASE_END_SHIFT_WEIGHT;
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
                Map<Item, Integer> workItems = FishWorkScanner.computeDumpableCounts(ctx.civilian(), true);
                if (workItems.isEmpty()) {
                    return CivilianAction.Status.SUCCEEDED;
                }
                currentAction = createDepositAction(targetStorage, workItems);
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
        return currentAction != null ? currentAction.name() : "fisher_end_shift_store";
    }

    private boolean beginNextDeposit(AiContext ctx) {
        FishWorkScanner.FisherySnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return false;
        }
        CivilianEntity civ = ctx.civilian();
        Map<Item, Integer> workItems = FishWorkScanner.computeDumpableCounts(civ, true);
        BlockPos storage = FishWorkScanner.findDepositStorage(ctx.level(), civ, snap, workItems);
        if (storage == null) {
            return false;
        }
        targetStorage = storage;
        double reach = FarmWorkScanner.workReach(civ);
        if (!storage.closerToCenterThan(civ.position(), reach)) {
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), storage, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            currentAction = createDepositAction(storage, workItems);
        }
        currentAction.start(ctx);
        return true;
    }

    private static TransferItemsAction createDepositAction(BlockPos storage, Map<Item, Integer> workItems) {
        Map<Item, Integer> remaining = new HashMap<>(workItems);
        return new TransferItemsAction(
                storage,
                TransferItemsAction.Mode.DEPOSIT,
                stack -> {
                    int want = remaining.getOrDefault(stack.getItem(), 0);
                    if (want <= 0) {
                        return 0;
                    }
                    int take = Math.min(want, stack.getCount());
                    remaining.put(stack.getItem(), want - take);
                    return take;
                },
                FisherUtility.TRANSFER_BASE_TICKS
        );
    }
}
