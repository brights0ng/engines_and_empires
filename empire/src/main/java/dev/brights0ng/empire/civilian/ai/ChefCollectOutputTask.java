// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.rules.ChefUtility;
import net.minecraft.core.BlockPos;

/**
 * Level-3 Chef task: collects finished cooked items waiting in Smoker/Furnace output slots inside valid
 * {@code KITCHEN} rooms, applying Culinary doubled-output / rookie fumble hooks and Culinary XP.
 */
public final class ChefCollectOutputTask implements CivilianTask {

    private final ChefWorkScanner scanner;
    @Nullable
    private BlockPos targetStation;
    @Nullable
    private CivilianAction currentAction;

    public ChefCollectOutputTask(ChefWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "chef_collect_output";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid() || snap.readyOutputTotal() <= 0) {
            return false;
        }
        return ChefWorkScanner.pocketFillFraction(ctx.civilian()) < 0.999;
    }

    @Override
    public double baseWeight() {
        return ChefUtility.BASE_COLLECT_OUTPUT_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        return ChefUtility.collectOutputUrgency(snap.readyOutputTotal());
    }

    @Override
    public MomentumPolicy momentumPolicy() {
        return MomentumPolicy.PRESERVE;
    }

    @Override
    public void start(AiContext ctx) {
        targetStation = null;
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
                if (status != CivilianAction.Status.SUCCEEDED || targetStation == null) {
                    return CivilianAction.Status.FAILED;
                }
                currentAction = new ChefStationAction(scanner, targetStation,
                        ChefStationAction.Mode.COLLECT_OUTPUT, null, 64);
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
        targetStation = null;
    }

    @Override
    public boolean canYieldCleanly() {
        return currentAction == null || currentAction.canYieldCleanly();
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "chef_collect_output";
    }

    private boolean beginNext(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        if (!snap.valid()) {
            return false;
        }
        CivilianEntity civ = ctx.civilian();
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ChefWorkScanner.StationEntry st : snap.stations()) {
            if (st.outputCount() <= 0) {
                continue;
            }
            double d2 = st.pos().distSqr(civ.blockPosition());
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                best = st.pos();
            }
        }
        if (best == null) {
            return false;
        }
        targetStation = best;
        double reach = FarmWorkScanner.workReach(civ);
        if (!best.closerToCenterThan(civ.position(), reach)) {
            BlockPos approach = FarmWorkScanner.approachPos(ctx.level(), ctx.empire(), best, civ.blockPosition());
            currentAction = new MoveToAction(approach, Math.min(2.5, reach), null, null);
        } else {
            currentAction = new ChefStationAction(scanner, best, ChefStationAction.Mode.COLLECT_OUTPUT, null, 64);
        }
        currentAction.start(ctx);
        return true;
    }
}
