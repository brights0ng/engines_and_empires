// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.Objects;

import dev.brights0ng.empire.civilian.CivilianEntity;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;

/**
 * Level-4 primitive for chasing and manually killing a flopping fish entity escaped during a rookie Angling fumble
 * (Bright, 2026-11-27). Gives up safely if the fish escapes back into water or runs out of range/time.
 */
public final class ChaseEscapedFishAction implements CivilianAction {

    private static final double CHASE_SPEED = 0.65;
    private static final double MAX_CHASE_DIST_SQ = 12.0 * 12.0;
    private static final int REPATH_INTERVAL = 8;
    private static final int ATTACK_COOLDOWN_TICKS = 12;
    private static final int MAX_FISH_IN_WATER_TICKS = 35;
    private static final int TIMEOUT_TICKS = 200;

    private final Mob fish;
    private final boolean creditWork;
    private int ticks;
    private int repathTicks;
    private int attackCooldown;
    private int fishInWaterTicks;

    public ChaseEscapedFishAction(Mob fish, boolean creditWork) {
        this.fish = Objects.requireNonNull(fish, "fish");
        this.creditWork = creditWork;
    }

    @Override
    public String name() {
        return "chase_escaped_fish";
    }

    @Override
    public void start(AiContext ctx) {
        ticks = 0;
        repathTicks = REPATH_INTERVAL;
        attackCooldown = 0;
        fishInWaterTicks = 0;
    }

    @Override
    public Status tick(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        if (creditWork) {
            civ.schedule().addWorkDoneTicks(1);
        }
        if (!fish.isAlive() || fish.isRemoved()) {
            civ.getNavigation().stop();
            return Status.SUCCEEDED;
        }
        ticks++;
        if (ticks >= TIMEOUT_TICKS || civ.distanceToSqr(fish) > MAX_CHASE_DIST_SQ) {
            civ.getNavigation().stop();
            return Status.FAILED;
        }
        if (fish.isInWater()) {
            fishInWaterTicks++;
            if (fishInWaterTicks >= MAX_FISH_IN_WATER_TICKS) {
                // Fish flopped back into the water and swam away.
                civ.getNavigation().stop();
                return Status.FAILED;
            }
        } else {
            fishInWaterTicks = 0;
        }

        if (attackCooldown > 0) {
            attackCooldown--;
        }

        civ.getLookControl().setLookAt(fish, 30.0F, 30.0F);
        double reach = Math.max(2.2, civ.derivedStats().meleeReach());
        if (civ.distanceToSqr(fish) <= reach * reach) {
            civ.getNavigation().stop();
            if (attackCooldown <= 0) {
                civ.swing(InteractionHand.MAIN_HAND);
                civ.doHurtTarget(fish);
                attackCooldown = ATTACK_COOLDOWN_TICKS;
                if (!fish.isAlive() || fish.isRemoved()) {
                    return Status.SUCCEEDED;
                }
            }
            return Status.RUNNING;
        }

        repathTicks++;
        if (repathTicks >= REPATH_INTERVAL || civ.getNavigation().isDone()) {
            repathTicks = 0;
            civ.getNavigation().moveTo(fish, CHASE_SPEED);
        }
        return Status.RUNNING;
    }

    @Override
    public void stop(AiContext ctx) {
        ctx.civilian().getNavigation().stop();
    }

    @Override
    public boolean canYieldCleanly() {
        return true;
    }
}
