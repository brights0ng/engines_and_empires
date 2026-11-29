// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.ChefUtility;
import net.minecraft.core.BlockPos;

/**
 * Level-3 Chef task: fetches the oldest non-rotting raw ingredients for the highest-nutrition smoking/smelting dish
 * available and loads them into a valid Smoker or Furnace inside a valid {@code KITCHEN} room (Bright, 2026-11-28).
 */
public final class ChefCookStationTask implements CivilianTask {

    private enum Phase {
        FETCH_MOVE,
        FETCH_TAKE,
        LOAD_MOVE,
        LOAD_PUT
    }

    private final ChefWorkScanner scanner;
    @Nullable
    private ChefWorkScanner.CookingPlan plan;
    @Nullable
    private BlockPos sourceStorage;
    private Phase phase = Phase.FETCH_MOVE;
    @Nullable
    private CivilianAction currentAction;

    public ChefCookStationTask(ChefWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "chef_cook_station";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        return snap.valid() && snap.bestCookingPlan() != null;
    }

    @Override
    public double baseWeight() {
        return ChefUtility.BASE_COOK_STATION_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        return ChefUtility.cookStationUrgency(snap.bestCookingPlan() != null);
    }

    @Override
    public void start(AiContext ctx) {
        plan = null;
        sourceStorage = null;
        currentAction = null;
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid() || snap.bestCookingPlan() == null) {
            return;
        }
        plan = snap.bestCookingPlan();
        int carried = ChefWorkScanner.countCarriedUsable(ctx.civilian(), plan.inputItem());
        if (carried >= plan.batchCount()) {
            startLoadStation(ctx);
        } else {
            sourceStorage = ChefWorkScanner.findOldestIngredientSource(ctx.level(), snap, plan.inputItem());
            if (sourceStorage != null) {
                startFetchIngredient(ctx, plan.batchCount() - carried);
            } else if (carried > 0) {
                startLoadStation(ctx);
            }
        }
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (currentAction == null || plan == null) {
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
                int carried = ChefWorkScanner.countCarriedUsable(ctx.civilian(), plan.inputItem());
                int need = Math.max(1, plan.batchCount() - carried);
                phase = Phase.FETCH_TAKE;
                currentAction = ChefStorageAction.withdrawOldestItem(scanner, sourceStorage, plan.inputItem(), need);
                currentAction.start(ctx);
                return CivilianAction.Status.RUNNING;
            }
            case FETCH_TAKE -> {
                if (ChefWorkScanner.countCarriedUsable(ctx.civilian(), plan.inputItem()) <= 0) {
                    return CivilianAction.Status.FAILED;
                }
                startLoadStation(ctx);
                return currentAction != null ? CivilianAction.Status.RUNNING : CivilianAction.Status.FAILED;
            }
            case LOAD_MOVE -> {
                phase = Phase.LOAD_PUT;
                currentAction = new ChefStationAction(scanner, plan.stationPos(),
                        ChefStationAction.Mode.LOAD_INPUT, plan.inputItem(), plan.batchCount());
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
        plan = null;
        sourceStorage = null;
    }

    @Override
    public boolean canYieldCleanly() {
        return currentAction == null || currentAction.canYieldCleanly();
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "chef_cook_station";
    }

    private void startFetchIngredient(AiContext ctx, int needCount) {
        CivilianEntity civ = ctx.civilian();
        double reach = FarmWorkScanner.workReach(civ);
        if (!sourceStorage.closerToCenterThan(civ.position(), reach)) {
            phase = Phase.FETCH_MOVE;
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), sourceStorage, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            phase = Phase.FETCH_TAKE;
            currentAction = ChefStorageAction.withdrawOldestItem(scanner, sourceStorage, plan.inputItem(), needCount);
        }
        currentAction.start(ctx);
    }

    private void startLoadStation(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        double reach = FarmWorkScanner.workReach(civ);
        if (!plan.stationPos().closerToCenterThan(civ.position(), reach)) {
            phase = Phase.LOAD_MOVE;
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), plan.stationPos(), civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            phase = Phase.LOAD_PUT;
            currentAction = new ChefStationAction(scanner, plan.stationPos(),
                    ChefStationAction.Mode.LOAD_INPUT, plan.inputItem(), plan.batchCount());
        }
        currentAction.start(ctx);
    }
}
