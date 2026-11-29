// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import javax.annotation.Nullable;

import dev.brights0ng.empire.data.WorkAssignment;
import dev.brights0ng.empire.rules.ChefUtility;
import dev.brights0ng.empire.rules.LocationKey;
import dev.brights0ng.empire.rules.Occupation;
import net.minecraft.core.BlockPos;

/**
 * Level-3 fallback Chef task: returns to the assigned cookhouse kitchen and idles naturally while waiting for stations
 * to finish cooking (rechecking every 3 seconds while a station is lit) or waiting for players to restock ingredients
 * (rechecking every 15 seconds when quiet).
 */
public final class ChefStandByCookhouseTask implements CivilianTask {

    private static final double RETURN_TRIGGER_DIST = IdleNearShedAction.LOITER_RADIUS;
    private static final double RETURN_REACH = 3.0;
    private static final int ACTIVE_COOK_RECHECK_TICKS = 60;

    private final ChefWorkScanner scanner;
    private final LocationResolver locations;
    @Nullable
    private CivilianAction currentAction;
    private boolean anyStationLit;

    public ChefStandByCookhouseTask(ChefWorkScanner scanner, LocationResolver locations) {
        this.scanner = scanner;
        this.locations = locations;
    }

    @Override
    public String name() {
        return "chef_stand_by_cookhouse";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        WorkAssignment work = ctx.civilian().workAssignment();
        return work != null
                && work.isOccupation()
                && work.occupation() == Occupation.CHEF
                && locations.resolve(ctx, LocationKey.WORK) != null;
    }

    @Override
    public double baseWeight() {
        return ChefUtility.BASE_WAIT_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        return 1.0;
    }

    @Override
    public MomentumPolicy momentumPolicy() {
        return MomentumPolicy.CLEAR;
    }

    @Override
    public boolean allowPeriodicRecheck() {
        return true;
    }

    @Override
    public int periodicRecheckIntervalTicks() {
        return anyStationLit ? ACTIVE_COOK_RECHECK_TICKS : ChefUtility.IDLE_WORK_RECHECK_TICKS;
    }

    @Override
    public void start(AiContext ctx) {
        ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
        anyStationLit = snap.valid() && snap.anyStationLit();
        BlockPos standSpot = locations.resolve(ctx, LocationKey.WORK);
        if (standSpot == null) {
            currentAction = null;
            return;
        }
        if (!standSpot.closerToCenterThan(ctx.civilian().position(), RETURN_TRIGGER_DIST)) {
            currentAction = new MoveToAction(standSpot, RETURN_REACH, null, null);
        } else {
            BlockPos focus = locations.resolveWorkShedFocus(ctx);
            currentAction = new IdleNearShedAction(standSpot, focus != null ? focus : standSpot);
        }
        currentAction.start(ctx);
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (ctx.civilian().tickCount % 40 == 0) {
            ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
            anyStationLit = snap.valid() && snap.anyStationLit();
        }
        if (currentAction == null) {
            start(ctx);
            if (currentAction == null) {
                return CivilianAction.Status.FAILED;
            }
        }
        CivilianAction.Status status = currentAction.tick(ctx);
        if (status != CivilianAction.Status.RUNNING) {
            currentAction.stop(ctx);
            boolean wasMove = currentAction instanceof MoveToAction;
            currentAction = null;
            if (wasMove) {
                BlockPos standSpot = locations.resolve(ctx, LocationKey.WORK);
                if (standSpot == null) {
                    return CivilianAction.Status.FAILED;
                }
                BlockPos focus = locations.resolveWorkShedFocus(ctx);
                currentAction = new IdleNearShedAction(standSpot, focus != null ? focus : standSpot);
                currentAction.start(ctx);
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
    }

    @Override
    public boolean canYieldCleanly() {
        return true;
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "idle_in_cookhouse";
    }
}
