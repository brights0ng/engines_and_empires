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
 * Level-3 Fisher interruption/chore task: deposits caught fish, junk, and treasure into {@code FISHERY} {@code SHED}
 * storage blocks. Never deposits personal meals or the fisher's active fishing rod during a shift, and preserves
 * primary fishing momentum across the interruption.
 */
public final class FisherDumpToStorageTask implements CivilianTask {

    private final FishWorkScanner scanner;
    @Nullable
    private BlockPos targetStorage;
    @Nullable
    private CivilianAction currentAction;

    public FisherDumpToStorageTask(FishWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "fisher_dump_storage";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        FishWorkScanner.FisherySnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return false;
        }
        Map<Item, Integer> dumpable = FishWorkScanner.computeDumpableCounts(ctx.civilian(), false);
        return FishWorkScanner.findDepositStorage(ctx.level(), ctx.civilian(), snap, dumpable) != null;
    }

    @Override
    public double baseWeight() {
        return FisherUtility.BASE_DUMP_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        FishWorkScanner.FisherySnapshot snap = scanner.scan(ctx);
        CivilianEntity civ = ctx.civilian();
        boolean mustDump = scanner.isInventoryOverflowed(civ)
                || FishWorkScanner.hasUnpickableStrayDrops(civ, snap);
        double fill = mustDump ? 1.0 : FarmWorkScanner.pocketFillFraction(civ);
        boolean hasWork = snap.hasFishingSpots() && (FishWorkScanner.hasFishingRod(civ) || snap.hasRodInShed());
        return FisherUtility.dumpUrgency(fill, hasWork);
    }

    @Override
    public MomentumPolicy momentumPolicy() {
        return MomentumPolicy.PRESERVE;
    }

    @Override
    public void start(AiContext ctx) {
        targetStorage = null;
        currentAction = null;
        beginDeposit(ctx);
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (currentAction == null) {
            return beginDeposit(ctx) ? CivilianAction.Status.RUNNING : CivilianAction.Status.SUCCEEDED;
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
                Map<Item, Integer> dumpable = FishWorkScanner.computeDumpableCounts(ctx.civilian(), false);
                if (dumpable.isEmpty()) {
                    scanner.clearInventoryOverflow();
                    return CivilianAction.Status.SUCCEEDED;
                }
                currentAction = createDepositAction(targetStorage, dumpable);
                currentAction.start(ctx);
                return CivilianAction.Status.RUNNING;
            }
            scanner.invalidate();
            if (status == CivilianAction.Status.SUCCEEDED) {
                if (beginDeposit(ctx)) {
                    return CivilianAction.Status.RUNNING;
                }
                scanner.clearInventoryOverflow();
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
        return currentAction != null ? currentAction.name() : "fisher_dump_storage";
    }

    private boolean beginDeposit(AiContext ctx) {
        FishWorkScanner.FisherySnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return false;
        }
        CivilianEntity civ = ctx.civilian();
        Map<Item, Integer> dumpable = FishWorkScanner.computeDumpableCounts(civ, false);
        BlockPos storage = FishWorkScanner.findDepositStorage(ctx.level(), civ, snap, dumpable);
        if (storage == null) {
            return false;
        }
        targetStorage = storage;
        double reach = FarmWorkScanner.workReach(civ);
        if (!storage.closerToCenterThan(civ.position(), reach)) {
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), storage, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            currentAction = createDepositAction(storage, dumpable);
        }
        currentAction.start(ctx);
        return true;
    }

    private static TransferItemsAction createDepositAction(BlockPos storage, Map<Item, Integer> dumpable) {
        Map<Item, Integer> remaining = new HashMap<>(dumpable);
        return new TransferItemsAction(
                storage,
                TransferItemsAction.Mode.DEPOSIT,
                stack -> {
                    if (FishingItems.isFishingRod(stack)) {
                        return 0;
                    }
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
