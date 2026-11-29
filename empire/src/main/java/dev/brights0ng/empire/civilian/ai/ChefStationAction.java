// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.Objects;

import javax.annotation.Nullable;

import dev.brights0ng.empire.EmpireContent;
import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.civilian.CivilianFulfilmentMeters;
import dev.brights0ng.empire.cook.FoodSpoilageBridge;
import dev.brights0ng.empire.rules.ChefUtility;
import dev.brights0ng.empire.rules.CivilianDerivedStats;
import dev.brights0ng.empire.rules.CivilianSkill;
import dev.brights0ng.empire.rules.CivilianSkills;
import dev.brights0ng.empire.rules.FarmerUtility;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Level-4 atomic action for interacting with vanilla cooking stations ({@link AbstractFurnaceBlockEntity}: Smoker and
 * Furnace):
 * <ul>
 *   <li>{@link Mode#LOAD_INPUT}: moves real non-rotting ingredients from pockets into slot 0.</li>
 *   <li>{@link Mode#LOAD_FUEL}: moves real burnable fuel from pockets into slot 1.</li>
 *   <li>{@link Mode#COLLECT_OUTPUT}: pulls finished cooked food from slot 2, applying Culinary skill doubled-output
 *       rolls ({@code 0% -> 20%} over {@code 0.5..1.0}) and rookie fumble outcomes (RIPE/STALE freshness degradation
 *       or {@code empire:charred_scrap}), awarding Culinary XP.</li>
 * </ul>
 */
public final class ChefStationAction implements CivilianAction {

    public enum Mode {
        LOAD_INPUT,
        LOAD_FUEL,
        COLLECT_OUTPUT
    }

    private static final double REACH_MARGIN = 1.1;

    private final ChefWorkScanner scanner;
    private final BlockPos stationPos;
    private final Mode mode;
    @Nullable
    private final Item targetItem;
    private final int maxCount;

    private int ticks;
    private int durationTicks = 1;
    private int movedCount;

    public ChefStationAction(ChefWorkScanner scanner, BlockPos stationPos, Mode mode,
                             @Nullable Item targetItem, int maxCount) {
        this.scanner = Objects.requireNonNull(scanner, "scanner");
        this.stationPos = Objects.requireNonNull(stationPos, "stationPos").immutable();
        this.mode = Objects.requireNonNull(mode, "mode");
        this.targetItem = targetItem;
        this.maxCount = Math.max(1, maxCount);
    }

    public int movedCount() {
        return movedCount;
    }

    @Override
    public String name() {
        return "station_" + mode.name().toLowerCase(java.util.Locale.ROOT) + "(" + stationPos.toShortString() + ")";
    }

    @Override
    public void start(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        ticks = 0;
        movedCount = 0;
        civ.getNavigation().stop();

        CivilianDerivedStats stats = civ.derivedStats();
        double productivity = CivilianFulfilmentMeters.evaluate(ctx.level(), civ).productivity();
        CivilianSkill skill = mode == Mode.LOAD_FUEL ? CivilianSkill.LOGISTICS : CivilianSkill.CULINARY;
        double traitSpeed = mode == Mode.LOAD_FUEL
                ? stats.routingEfficiencyMultiplier()
                : stats.fineWorkSpeedMultiplier();
        double skillSpeed = CivilianSkills.speedMultiplier(civ.skills().level(skill));
        durationTicks = FarmerUtility.scaledWorkTicks(
                ChefUtility.STATION_INTERACT_BASE_TICKS, traitSpeed, productivity, skillSpeed);
    }

    @Override
    public Status tick(AiContext ctx) {
        ServerLevel level = ctx.level();
        CivilianEntity civ = ctx.civilian();
        if (!level.hasChunkAt(stationPos)) {
            return Status.FAILED;
        }
        double maxReach = civ.derivedStats().blockReach() + REACH_MARGIN;
        if (!stationPos.closerToCenterThan(civ.position(), maxReach)) {
            return Status.FAILED;
        }
        BlockEntity be = level.getBlockEntity(stationPos);
        if (!(be instanceof AbstractFurnaceBlockEntity furnace)) {
            return Status.FAILED;
        }

        ticks++;
        civ.getLookControl().setLookAt(
                stationPos.getX() + 0.5, stationPos.getY() + 0.5, stationPos.getZ() + 0.5, 30.0F, 30.0F);
        if (ticks == 1) {
            civ.swing(InteractionHand.MAIN_HAND);
        }
        civ.schedule().addWorkDoneTicks(1);

        if (ticks < durationTicks) {
            return Status.RUNNING;
        }

        boolean ok = switch (mode) {
            case LOAD_INPUT -> executeLoadInput(level, civ, furnace);
            case LOAD_FUEL -> executeLoadFuel(level, civ, furnace);
            case COLLECT_OUTPUT -> executeCollectOutput(level, civ, furnace);
        };
        scanner.invalidate();
        return ok ? Status.SUCCEEDED : Status.FAILED;
    }

    @Override
    public void stop(AiContext ctx) {
    }

    @Override
    public boolean canYieldCleanly() {
        return ticks >= durationTicks;
    }

    private boolean executeLoadInput(ServerLevel level, CivilianEntity civ, AbstractFurnaceBlockEntity furnace) {
        if (targetItem == null) {
            return false;
        }
        ItemStack slot0 = furnace.getItem(CookhouseContainers.FURNACE_INPUT_SLOT);
        if (!slot0.isEmpty() && !slot0.is(targetItem)) {
            return false;
        }
        int cap = Math.min(targetItem.getDefaultMaxStackSize(), furnace.getMaxStackSize());
        int space = slot0.isEmpty() ? cap : Math.max(0, cap - slot0.getCount());
        int want = Math.min(maxCount, space);
        if (want <= 0) {
            return false;
        }

        FoodSpoilageBridge spoilage = FoodSpoilageBridge.get();
        int moved = 0;
        while (moved < want) {
            ItemStack one = takeOldestCarried(civ, st -> st.is(targetItem) && spoilage.usableNonRottingCount(st) > 0, 1);
            if (one.isEmpty()) {
                break;
            }
            if (slot0.isEmpty()) {
                furnace.setItem(CookhouseContainers.FURNACE_INPUT_SLOT, one);
                slot0 = furnace.getItem(CookhouseContainers.FURNACE_INPUT_SLOT);
            } else {
                slot0.grow(one.getCount());
            }
            moved += one.getCount();
        }
        if (moved <= 0) {
            return false;
        }
        furnace.setChanged();
        movedCount = moved;
        level.playSound(null, stationPos, SoundEvents.SMOKER_SMOKE, SoundSource.BLOCKS, 0.45F, 1.0F);
        civ.awardSkillActionXp(level, CivilianSkill.LOGISTICS, CivilianSkills.transferBaseXp(moved));
        return true;
    }

    private boolean executeLoadFuel(ServerLevel level, CivilianEntity civ, AbstractFurnaceBlockEntity furnace) {
        ItemStack slot1 = furnace.getItem(CookhouseContainers.FURNACE_FUEL_SLOT);
        RecipeType<?> recipeType = CookhouseContainers.vanillaCookingRecipeType(furnace);
        int moved = 0;

        // Pick highest-priority fuel carried (matching slot1 if non-empty).
        Item chosenFuel = slot1.isEmpty() ? pickBestCarriedFuel(civ, recipeType) : slot1.getItem();
        if (chosenFuel == null) {
            return false;
        }
        int cap = Math.min(chosenFuel.getDefaultMaxStackSize(), furnace.getMaxStackSize());
        int space = slot1.isEmpty() ? cap : Math.max(0, cap - slot1.getCount());
        int want = Math.min(maxCount, space);
        if (want <= 0) {
            return false;
        }

        ItemStack taken = takeCarriedMatching(civ, st -> st.is(chosenFuel), want);
        if (taken.isEmpty()) {
            return false;
        }
        if (slot1.isEmpty()) {
            furnace.setItem(CookhouseContainers.FURNACE_FUEL_SLOT, taken);
        } else {
            slot1.grow(taken.getCount());
        }
        moved = taken.getCount();
        furnace.setChanged();
        movedCount = moved;
        level.playSound(null, stationPos, SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 0.35F, 1.1F);
        civ.awardSkillActionXp(level, CivilianSkill.LOGISTICS, CivilianSkills.transferBaseXp(moved));
        return true;
    }

    private boolean executeCollectOutput(ServerLevel level, CivilianEntity civ, AbstractFurnaceBlockEntity furnace) {
        ItemStack out = furnace.getItem(CookhouseContainers.FURNACE_OUTPUT_SLOT);
        if (out.isEmpty()) {
            return false;
        }
        ItemStack extracted = furnace.removeItem(CookhouseContainers.FURNACE_OUTPUT_SLOT, out.getCount());
        if (extracted.isEmpty()) {
            return false;
        }
        furnace.setChanged();
        int count = extracted.getCount();
        movedCount = count;

        double skillLevel = civ.skills().level(CivilianSkill.CULINARY);
        double fumbleChance = civ.currentFumbleChance(CivilianSkill.CULINARY);
        double doubleChance = ChefUtility.doubleOutputChance(skillLevel);
        boolean isFood = extracted.getFoodProperties(null) != null;

        int normalGood = 0;
        int ripeFumbles = 0;
        int staleFumbles = 0;
        int charredFumbles = 0;

        for (int i = 0; i < count; i++) {
            if (isFood && fumbleChance > 0.0 && civ.getRandom().nextDouble() < fumbleChance) {
                ChefUtility.FumbleOutcome outcome = ChefUtility.pickFumbleOutcome(
                        FoodSpoilageBridge.get().isLoaded(), civ.getRandom().nextDouble());
                switch (outcome) {
                    case LOWER_FRESHNESS_RIPE -> ripeFumbles++;
                    case LOWER_FRESHNESS_STALE -> staleFumbles++;
                    case CHARRED_SCRAP -> charredFumbles++;
                }
            } else {
                normalGood++;
                if (isFood && doubleChance > 0.0 && civ.getRandom().nextDouble() < doubleChance) {
                    normalGood++;
                }
            }
        }

        if (normalGood > 0) {
            ItemStack goodStack = extracted.copyWithCount(normalGood);
            giveOrDrop(level, civ, goodStack);
            scanner.recordProducedOutput(extracted.getItem(), normalGood);
        }
        if (ripeFumbles > 0) {
            ItemStack ripeStack = extracted.copyWithCount(ripeFumbles);
            FoodSpoilageBridge.get().degradeToRipe(ripeStack);
            giveOrDrop(level, civ, ripeStack);
            scanner.recordProducedOutput(extracted.getItem(), ripeFumbles);
        }
        if (staleFumbles > 0) {
            ItemStack staleStack = extracted.copyWithCount(staleFumbles);
            FoodSpoilageBridge.get().degradeToStale(staleStack);
            giveOrDrop(level, civ, staleStack);
            scanner.recordProducedOutput(extracted.getItem(), staleFumbles);
        }
        if (charredFumbles > 0) {
            ItemStack scrap = new ItemStack(EmpireContent.CHARRED_SCRAP.get(), charredFumbles);
            giveOrDrop(level, civ, scrap);
            scanner.recordProducedOutput(EmpireContent.CHARRED_SCRAP.get(), charredFumbles);
            level.playSound(null, stationPos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.45F, 1.2F);
        } else {
            level.playSound(null, stationPos, SoundEvents.ITEM_PICKUP, SoundSource.BLOCKS, 0.4F, 1.0F);
        }

        double skillExh = CivilianSkills.exhaustionMultiplier(skillLevel);
        civ.food().addExhaustion((float) (ChefUtility.COOK_EXHAUSTION
                * civ.derivedStats().activityExhaustionMultiplier() * skillExh));

        double rawXp = Math.min(20.0,
                CivilianSkills.COOK_ITEM_BASE_XP * (count - charredFumbles)
                        + CivilianSkills.COOK_ITEM_BASE_XP * CivilianSkills.FUMBLE_ATTEMPT_XP_FACTOR * charredFumbles);
        civ.awardSkillActionXp(level, CivilianSkill.CULINARY, rawXp);
        return true;
    }

    @Nullable
    private static Item pickBestCarriedFuel(CivilianEntity civ, @Nullable RecipeType<?> recipeType) {
        Item best = null;
        int bestPriority = -1;
        SimpleContainer inv = civ.inventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (CookhouseContainers.isChefFuel(st, recipeType)) {
                int p = CookhouseContainers.fuelPriority(st);
                if (p > bestPriority) {
                    bestPriority = p;
                    best = st.getItem();
                }
            }
        }
        ItemStack main = civ.getMainHandItem();
        if (!main.isEmpty() && !civ.isUsingItem() && CookhouseContainers.isChefFuel(main, recipeType)) {
            int p = CookhouseContainers.fuelPriority(main);
            if (p > bestPriority) {
                best = main.getItem();
            }
        }
        return best;
    }

    private static ItemStack takeOldestCarried(CivilianEntity civ, java.util.function.Predicate<ItemStack> filter,
                                               int maxTake) {
        FoodSpoilageBridge spoilage = FoodSpoilageBridge.get();
        SimpleContainer inv = civ.inventory();
        int bestSlot = -1;
        long bestAge = -1L;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && filter.test(st)) {
                long age = spoilage.oldestNonRottingAgeTicks(st);
                if (age > bestAge) {
                    bestAge = age;
                    bestSlot = i;
                }
            }
        }
        ItemStack main = civ.getMainHandItem();
        if (!main.isEmpty() && !civ.isUsingItem() && filter.test(main)) {
            long age = spoilage.oldestNonRottingAgeTicks(main);
            if (age > bestAge) {
                int avail = spoilage.selectOldestNonRottingOnTop(main);
                int n = Math.min(maxTake, Math.max(0, avail));
                if (n > 0) {
                    ItemStack taken = main.split(n);
                    if (main.isEmpty()) {
                        civ.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                    }
                    return taken;
                }
            }
        }
        if (bestSlot >= 0) {
            ItemStack st = inv.getItem(bestSlot);
            int avail = spoilage.selectOldestNonRottingOnTop(st);
            int n = Math.min(maxTake, Math.max(0, avail));
            if (n > 0) {
                ItemStack taken = st.split(n);
                if (st.isEmpty()) {
                    inv.setItem(bestSlot, ItemStack.EMPTY);
                }
                return taken;
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack takeCarriedMatching(CivilianEntity civ, java.util.function.Predicate<ItemStack> filter,
                                                 int maxTake) {
        ItemStack result = ItemStack.EMPTY;
        int need = maxTake;
        SimpleContainer inv = civ.inventory();
        for (int i = 0; i < inv.getContainerSize() && need > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || !filter.test(st)) {
                continue;
            }
            int take = Math.min(need, st.getCount());
            ItemStack part = st.split(take);
            if (st.isEmpty()) {
                inv.setItem(i, ItemStack.EMPTY);
            }
            if (result.isEmpty()) {
                result = part;
            } else {
                result.grow(part.getCount());
            }
            need -= take;
        }
        if (need > 0) {
            ItemStack main = civ.getMainHandItem();
            if (!main.isEmpty() && !civ.isUsingItem() && filter.test(main)) {
                int take = Math.min(need, main.getCount());
                ItemStack part = main.split(take);
                if (main.isEmpty()) {
                    civ.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                }
                if (result.isEmpty()) {
                    result = part;
                } else {
                    result.grow(part.getCount());
                }
            }
        }
        return result;
    }

    private static void giveOrDrop(ServerLevel level, CivilianEntity civ, ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        ItemStack rem = civ.inventory().addItem(stack);
        if (!rem.isEmpty()) {
            Block.popResource(level, civ.blockPosition(), rem);
        }
    }
}
