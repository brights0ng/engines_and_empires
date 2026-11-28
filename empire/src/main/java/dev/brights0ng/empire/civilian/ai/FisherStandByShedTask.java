// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import javax.annotation.Nullable;

import dev.brights0ng.empire.data.WorkAssignment;
import dev.brights0ng.empire.rules.FisherUtility;
import dev.brights0ng.empire.rules.LocationKey;
import dev.brights0ng.empire.rules.Occupation;
import net.minecraft.core.BlockPos;

/**
 * Level-3 fallback Fisher task: returns to the assigned fishery's seed shed area when there is no valid dock/waters
 * or no fishing rod available, and idles naturally via {@link IdleNearShedAction} while rechecking every 15 seconds.
 */
public final class FisherStandByShedTask implements CivilianTask {

    private static final double RETURN_TRIGGER_DIST = IdleNearShedAction.LOITER_RADIUS;
    private static final double RETURN_REACH = 3.0;

    private final LocationResolver locations;
    @Nullable
    private CivilianAction currentAction;

    public FisherStandByShedTask(LocationResolver locations) {
        this.locations = locations;
    }

    @Override
    public String name() {
        return "fisher_stand_by_shed";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        WorkAssignment work = ctx.civilian().workAssignment();
        return work != null
                && work.isOccupation()
                && work.occupation() == Occupation.FISHER
                && locations.resolve(ctx, LocationKey.WORK) != null;
    }

    @Override
    public double baseWeight() {
        return FisherUtility.BASE_WAIT_WEIGHT;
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
        return FisherUtility.IDLE_WORK_RECHECK_TICKS;
    }

    @Override
    public void start(AiContext ctx) {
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
        return currentAction != null ? currentAction.name() : "idle_near_shed";
    }
}
