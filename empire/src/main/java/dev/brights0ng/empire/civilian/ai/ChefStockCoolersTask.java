// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.ChefUtility;
import net.minecraft.core.BlockPos;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

/**
 * Level-3 Chef task: keeps valid cooling blocks (Simple Spoilage Ice Chests and Cold Sweat Iceboxes) stocked with
 * ice/snow coolants fetched from regular cookhouse storage (Bright, 2026-11-28).
 */
public final class ChefStockCoolersTask implements CivilianTask {

    private enum Phase {
        FETCH_MOVE,
        FETCH_TAKE,
        LOAD_MOVE,
        LOAD_PUT
    }

    private final ChefWorkScanner scanner;
    @Nullable
    private BlockPos targetCooler;
    @Nullable
    private BlockPos sourceStorage;
    private int neededCoolant;
    private Phase phase = Phase.FETCH_MOVE;
    @Nullable
    private CivilianAction currentAction;

    public ChefStockCoolersTask(ChefWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "chef_stock_coolers";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid() || (snap.emptyCoolers() <= 0 && snap.lowCoolers() <= 0)) {
            return false;
        }
        BlockPos cooler = pickNeediestCooler(ctx, snap);
        if (cooler == null) {
            return false;
        }
        if (countCarriedCoolant(ctx, cooler) > 0) {
            return true;
        }
        return ChefWorkScanner.findCoolantSourceStorage(ctx.level(), snap, cooler) != null;
    }

    @Override
    public double baseWeight() {
        return ChefUtility.BASE_STOCK_COOLERS_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        return ChefUtility.stockCoolersUrgency(snap.emptyCoolers(), snap.lowCoolers());
    }

    @Override
    public MomentumPolicy momentumPolicy() {
        return MomentumPolicy.PRESERVE;
    }

    @Override
    public void start(AiContext ctx) {
        targetCooler = null;
        sourceStorage = null;
        currentAction = null;
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return;
        }
        targetCooler = pickNeediestCooler(ctx, snap);
        if (targetCooler == null) {
            return;
        }
        int cur = CookhouseContainers.coolerFuelCount(ctx.level(), targetCooler);
        neededCoolant = Math.max(1, CookhouseContainers.COOLER_TARGET_COOLANT - cur);

        if (countCarriedCoolant(ctx, targetCooler) > 0) {
            startLoadCooler(ctx);
        } else {
            sourceStorage = ChefWorkScanner.findCoolantSourceStorage(ctx.level(), snap, targetCooler);
            if (sourceStorage == null) {
                return;
            }
            startFetchCoolant(ctx);
        }
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (currentAction == null || targetCooler == null) {
            return CivilianAction.Status.FAILED;
        }
        CivilianAction.Status status = currentAction.tick(ctx);
        if (status == CivilianAction.Status.RUNNING) {
            return CivilianAction.Status.RUNNING;
        }
        currentAction.stop(ctx);
        currentAction = null;

        if (status != CivilianAction.Status.SUCCEEDED) {
            return CivilianAction.Status.FAILED;
        }
        switch (phase) {
            case FETCH_MOVE -> {
                if (sourceStorage == null) {
                    return CivilianAction.Status.FAILED;
                }
                phase = Phase.FETCH_TAKE;
                currentAction = ChefStorageAction.withdrawCoolant(scanner, sourceStorage, targetCooler, neededCoolant);
                currentAction.start(ctx);
                return CivilianAction.Status.RUNNING;
            }
            case FETCH_TAKE -> {
                if (countCarriedCoolant(ctx, targetCooler) <= 0) {
                    return CivilianAction.Status.FAILED;
                }
                startLoadCooler(ctx);
                return currentAction != null ? CivilianAction.Status.RUNNING : CivilianAction.Status.FAILED;
            }
            case LOAD_MOVE -> {
                phase = Phase.LOAD_PUT;
                currentAction = ChefStorageAction.depositCoolant(scanner, targetCooler, neededCoolant);
                currentAction.start(ctx);
                return CivilianAction.Status.RUNNING;
            }
            case LOAD_PUT -> {
                scanner.invalidate();
                return CivilianAction.Status.SUCCEEDED;
            }
        }
        return CivilianAction.Status.SUCCEEDED;
    }

    @Override
    public void stop(AiContext ctx) {
        if (currentAction != null) {
            currentAction.stop(ctx);
            currentAction = null;
        }
        targetCooler = null;
        sourceStorage = null;
    }

    @Override
    public boolean canYieldCleanly() {
        return currentAction == null || currentAction.canYieldCleanly();
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "chef_stock_coolers";
    }

    private void startFetchCoolant(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        double reach = FarmWorkScanner.workReach(civ);
        if (!sourceStorage.closerToCenterThan(civ.position(), reach)) {
            phase = Phase.FETCH_MOVE;
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), sourceStorage, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            phase = Phase.FETCH_TAKE;
            currentAction = ChefStorageAction.withdrawCoolant(scanner, sourceStorage, targetCooler, neededCoolant);
        }
        currentAction.start(ctx);
    }

    private void startLoadCooler(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        double reach = FarmWorkScanner.workReach(civ);
        if (!targetCooler.closerToCenterThan(civ.position(), reach)) {
            phase = Phase.LOAD_MOVE;
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), targetCooler, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            phase = Phase.LOAD_PUT;
            currentAction = ChefStorageAction.depositCoolant(scanner, targetCooler, neededCoolant);
        }
        currentAction.start(ctx);
    }

    @Nullable
    private static BlockPos pickNeediestCooler(AiContext ctx, ChefWorkScanner.CookhouseSnapshot snap) {
        BlockPos best = null;
        int lowestCount = Integer.MAX_VALUE;
        for (ChefWorkScanner.StorageEntry entry : snap.coolers()) {
            int count = CookhouseContainers.coolerFuelCount(ctx.level(), entry.pos());
            if (count <= CookhouseContainers.COOLER_LOW_COOLANT && count < lowestCount) {
                lowestCount = count;
                best = entry.pos();
            }
        }
        return best;
    }

    private static int countCarriedCoolant(AiContext ctx, BlockPos coolerPos) {
        int total = 0;
        SimpleContainer inv = ctx.civilian().inventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && CookhouseContainers.isCoolantFor(ctx.level(), coolerPos, st)) {
                total += st.getCount();
            }
        }
        return total;
    }
}
