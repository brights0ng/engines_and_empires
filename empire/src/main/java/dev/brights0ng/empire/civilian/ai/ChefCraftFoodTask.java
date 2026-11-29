// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.Map;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.ChefUtility;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;

/**
 * Level-3 Chef task: fetches the oldest non-rotting ingredients required by the highest-nutrition live
 * {@code RecipeType.CRAFTING} food recipe, walks to a Crafting Table in the cookhouse, and executes
 * {@link ChefCraftFoodAction} (Bright, 2026-11-28).
 */
public final class ChefCraftFoodTask implements CivilianTask {

    private enum Phase {
        FETCH_MOVE,
        FETCH_TAKE,
        CRAFT_MOVE,
        CRAFT_EXEC
    }

    private final ChefWorkScanner scanner;
    @Nullable
    private ChefWorkScanner.CraftingPlan plan;
    @Nullable
    private Item fetchingItem;
    private int fetchingCount;
    @Nullable
    private BlockPos sourceStorage;
    private Phase phase = Phase.FETCH_MOVE;
    @Nullable
    private CivilianAction currentAction;

    public ChefCraftFoodTask(ChefWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "chef_craft_food";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        return snap.valid() && snap.bestCraftingPlan() != null;
    }

    @Override
    public double baseWeight() {
        return ChefUtility.BASE_CRAFT_FOOD_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        ChefWorkScanner.CraftingPlan craft = snap.bestCraftingPlan();
        if (craft == null) {
            return 0.0;
        }
        int bestSmelt = snap.bestCookingPlan() != null ? snap.bestCookingPlan().outputNutrition() : 0;
        return ChefUtility.craftFoodUrgency(true, craft.outputNutrition(), bestSmelt);
    }

    @Override
    public void start(AiContext ctx) {
        plan = null;
        fetchingItem = null;
        sourceStorage = null;
        currentAction = null;
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid() || snap.bestCraftingPlan() == null) {
            return;
        }
        plan = snap.bestCraftingPlan();
        advanceStep(ctx, snap);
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
                if (sourceStorage == null || fetchingItem == null) {
                    return CivilianAction.Status.FAILED;
                }
                phase = Phase.FETCH_TAKE;
                currentAction = ChefStorageAction.withdrawOldestItem(scanner, sourceStorage, fetchingItem, fetchingCount);
                currentAction.start(ctx);
                return CivilianAction.Status.RUNNING;
            }
            case FETCH_TAKE -> {
                ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
                if (!snap.valid()) {
                    return CivilianAction.Status.FAILED;
                }
                return advanceStep(ctx, snap) ? CivilianAction.Status.RUNNING : CivilianAction.Status.FAILED;
            }
            case CRAFT_MOVE -> {
                phase = Phase.CRAFT_EXEC;
                currentAction = new ChefCraftFoodAction(scanner, plan);
                currentAction.start(ctx);
                return CivilianAction.Status.RUNNING;
            }
            case CRAFT_EXEC -> {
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
        fetchingItem = null;
        sourceStorage = null;
    }

    @Override
    public boolean canYieldCleanly() {
        return currentAction == null || currentAction.canYieldCleanly();
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "chef_craft_food";
    }

    private boolean advanceStep(AiContext ctx, ChefWorkScanner.CookhouseSnapshot snap) {
        if (plan == null) {
            return false;
        }
        CivilianEntity civ = ctx.civilian();
        for (Map.Entry<Item, Integer> req : plan.neededCounts().entrySet()) {
            int have = ChefWorkScanner.countCarriedUsable(civ, req.getKey());
            int missing = req.getValue() - have;
            if (missing > 0) {
                BlockPos src = ChefWorkScanner.findOldestIngredientSource(ctx.level(), snap, req.getKey());
                if (src == null) {
                    return false;
                }
                fetchingItem = req.getKey();
                fetchingCount = missing;
                sourceStorage = src;
                double reach = FarmWorkScanner.workReach(civ);
                if (!src.closerToCenterThan(civ.position(), reach)) {
                    phase = Phase.FETCH_MOVE;
                    BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), src, civ.blockPosition());
                    currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
                } else {
                    phase = Phase.FETCH_TAKE;
                    currentAction = ChefStorageAction.withdrawOldestItem(scanner, src, fetchingItem, fetchingCount);
                }
                currentAction.start(ctx);
                return true;
            }
        }
        // All ingredients carried — walk to Crafting Table and execute live recipe!
        fetchingItem = null;
        sourceStorage = null;
        double reach = FarmWorkScanner.workReach(civ);
        if (!plan.tablePos().closerToCenterThan(civ.position(), reach)) {
            phase = Phase.CRAFT_MOVE;
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), plan.tablePos(), civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            phase = Phase.CRAFT_EXEC;
            currentAction = new ChefCraftFoodAction(scanner, plan);
        }
        currentAction.start(ctx);
        return true;
    }
}
