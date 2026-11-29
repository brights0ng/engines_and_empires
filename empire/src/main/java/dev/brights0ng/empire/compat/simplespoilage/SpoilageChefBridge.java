// Written by Gemini.
package dev.brights0ng.empire.compat.simplespoilage;

import java.util.List;

import dev.brights0ng.empire.cook.FoodSpoilageBridge;
import dev.brights0ng.simplespoilage.Cohort;
import dev.brights0ng.simplespoilage.FoodFreshness;
import dev.brights0ng.simplespoilage.FoodStage;
import dev.brights0ng.simplespoilage.SpoilClock;
import dev.brights0ng.simplespoilage.SpoilTimes;
import dev.brights0ng.simplespoilage.Spoilage;
import dev.brights0ng.simplespoilage.icechest.IceChestInventory;
import net.minecraft.world.item.ItemStack;

/**
 * Simple Spoilage implementation of {@link FoodSpoilageBridge} for Chef cooking and cooler stocking.
 */
final class SpoilageChefBridge implements FoodSpoilageBridge {

    private static final double RIPE_FUMBLE_FRACTION = 0.35;
    private static final double STALE_FUMBLE_FRACTION = 0.25;

    @Override
    public boolean isLoaded() {
        return true;
    }

    @Override
    public int usableNonRottingCount(ItemStack stack) {
        if (stack.isEmpty()) {
            return 0;
        }
        if (!Spoilage.isSpoilable(stack)) {
            return stack.getCount();
        }
        long now = SpoilClock.now();
        if (now < 0) {
            return stack.getCount();
        }
        FoodFreshness view = Spoilage.view(stack, now);
        SpoilTimes times = Spoilage.times();
        int usable = 0;
        for (Cohort cohort : view.cohorts()) {
            if (cohort.count() > 0 && times.stage(now - cohort.born()) != FoodStage.ROTTING) {
                usable += cohort.count();
            }
        }
        return usable;
    }

    @Override
    public long oldestNonRottingAgeTicks(ItemStack stack) {
        if (stack.isEmpty()) {
            return -1L;
        }
        if (!Spoilage.isSpoilable(stack)) {
            return 0L;
        }
        long now = SpoilClock.now();
        if (now < 0) {
            return 0L;
        }
        FoodFreshness view = Spoilage.view(stack, now);
        SpoilTimes times = Spoilage.times();
        long oldest = -1L;
        for (Cohort cohort : view.cohorts()) {
            if (cohort.count() <= 0) {
                continue;
            }
            long age = Math.max(0L, now - cohort.born());
            if (times.stage(age) != FoodStage.ROTTING && age > oldest) {
                oldest = age;
            }
        }
        return oldest;
    }

    @Override
    public int selectOldestNonRottingOnTop(ItemStack stack) {
        if (stack.isEmpty()) {
            return 0;
        }
        if (!Spoilage.isSpoilable(stack)) {
            return stack.getCount();
        }
        long now = SpoilClock.now();
        if (now < 0) {
            return stack.getCount();
        }
        FoodFreshness view = Spoilage.view(stack, now);
        SpoilTimes times = Spoilage.times();
        List<Cohort> cohorts = view.cohorts();
        int bestIdx = -1;
        long bestAge = -1L;
        for (int i = 0; i < cohorts.size(); i++) {
            Cohort c = cohorts.get(i);
            if (c.count() <= 0) {
                continue;
            }
            long age = Math.max(0L, now - c.born());
            if (times.stage(age) != FoodStage.ROTTING && age >= bestAge) {
                bestAge = age;
                bestIdx = i;
            }
        }
        if (bestIdx < 0) {
            return 0;
        }
        if (view.top() != bestIdx || Spoilage.stored(stack) == null) {
            Spoilage.write(stack, new FoodFreshness(cohorts, bestIdx));
        }
        return cohorts.get(bestIdx).count();
    }

    @Override
    public void degradeToRipe(ItemStack stack) {
        degradeToStage(stack, FoodStage.RIPE, RIPE_FUMBLE_FRACTION);
    }

    @Override
    public void degradeToStale(ItemStack stack) {
        degradeToStage(stack, FoodStage.STALE, STALE_FUMBLE_FRACTION);
    }

    private static void degradeToStage(ItemStack stack, FoodStage stage, double fraction) {
        if (!Spoilage.isSpoilable(stack)) {
            return;
        }
        long now = SpoilClock.now();
        if (now < 0) {
            return;
        }
        long targetAge = Spoilage.times().ageWithin(stage, fraction);
        Spoilage.write(stack, FoodFreshness.born(now - targetAge, stack.getCount()));
        Spoilage.markClimate(stack, now);
    }

    @Override
    public boolean isIceChestCoolant(ItemStack stack) {
        return IceChestInventory.coolingTicks(stack) > 0;
    }
}
