// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import javax.annotation.Nullable;

import dev.brights0ng.empire.rules.FisherUtility;
import net.minecraft.world.entity.Mob;

/**
 * Level-3 Fisher interruption task: chases down and manually kills an escaped flopping fish spawned by a rookie
 * Angling fumble (Bright, 2026-11-27), preserving primary fishing momentum.
 */
public final class ChaseEscapedFishTask implements CivilianTask {

    private final FishWorkScanner scanner;
    @Nullable
    private ChaseEscapedFishAction currentAction;

    public ChaseEscapedFishTask(FishWorkScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public String name() {
        return "fisher_chase_escaped_fish";
    }

    @Override
    public boolean isEligible(AiContext ctx) {
        return scanner.resolveEscapedFish(ctx.level(), ctx.civilian()) != null;
    }

    @Override
    public double baseWeight() {
        return FisherUtility.BASE_CHASE_FISH_WEIGHT;
    }

    @Override
    public double urgency(AiContext ctx) {
        return FisherUtility.chaseFishUrgency(isEligible(ctx));
    }

    @Override
    public MomentumPolicy momentumPolicy() {
        return MomentumPolicy.PRESERVE;
    }

    @Override
    public void start(AiContext ctx) {
        currentAction = null;
        Mob fish = scanner.resolveEscapedFish(ctx.level(), ctx.civilian());
        if (fish != null) {
            currentAction = new ChaseEscapedFishAction(fish, true);
            currentAction.start(ctx);
        }
    }

    @Override
    public CivilianAction.Status tick(AiContext ctx) {
        if (currentAction == null) {
            scanner.clearEscapedFish();
            return CivilianAction.Status.SUCCEEDED;
        }
        CivilianAction.Status status = currentAction.tick(ctx);
        if (status != CivilianAction.Status.RUNNING) {
            currentAction.stop(ctx);
            currentAction = null;
            scanner.clearEscapedFish();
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
    }

    @Override
    public String activeActionName() {
        return currentAction != null ? currentAction.name() : "chase_escaped_fish";
    }
}
