// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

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
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.level.block.Block;

/**
 * Level-4 atomic action: stands at a Crafting Table, plays hand-swing animations and crafting sounds over a
 * Culinary-scaled duration, consumes real non-rotting ingredients from pockets (oldest first), executes the live
 * {@link CraftingRecipe}, returns container remainders (e.g. buckets/bottles), and applies Culinary doubled-output
 * bonus or rookie fumble outcomes (RIPE/STALE freshness degradation or {@code empire:charred_scrap}).
 */
public final class ChefCraftFoodAction implements CivilianAction {

    private static final double REACH_MARGIN = 1.1;

    private final ChefWorkScanner scanner;
    private final ChefWorkScanner.CraftingPlan plan;

    private int ticks;
    private int durationTicks = 1;
    private boolean fumbled;
    private boolean doubled;
    private ItemStack produced = ItemStack.EMPTY;

    public ChefCraftFoodAction(ChefWorkScanner scanner, ChefWorkScanner.CraftingPlan plan) {
        this.scanner = Objects.requireNonNull(scanner, "scanner");
        this.plan = Objects.requireNonNull(plan, "plan");
    }

    public boolean fumbled() {
        return fumbled;
    }

    public boolean doubled() {
        return doubled;
    }

    public ItemStack produced() {
        return produced;
    }

    @Override
    public String name() {
        return "craft_food(" + plan.tablePos().toShortString() + ")";
    }

    @Override
    public void start(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        ticks = 0;
        fumbled = false;
        doubled = false;
        produced = ItemStack.EMPTY;
        civ.getNavigation().stop();

        CivilianDerivedStats stats = civ.derivedStats();
        double productivity = CivilianFulfilmentMeters.evaluate(ctx.level(), civ).productivity();
        double skillSpeed = CivilianSkills.speedMultiplier(civ.skills().level(CivilianSkill.CULINARY));
        durationTicks = FarmerUtility.scaledWorkTicks(
                ChefUtility.CRAFT_FOOD_BASE_TICKS, stats.fineWorkSpeedMultiplier(), productivity, skillSpeed);
    }

    @Override
    public Status tick(AiContext ctx) {
        ServerLevel level = ctx.level();
        CivilianEntity civ = ctx.civilian();
        BlockPos table = plan.tablePos();
        if (!level.hasChunkAt(table)) {
            return Status.FAILED;
        }
        double maxReach = civ.derivedStats().blockReach() + REACH_MARGIN;
        if (!table.closerToCenterThan(civ.position(), maxReach)) {
            return Status.FAILED;
        }
        // Verify we still carry all needed non-rotting ingredients.
        for (var entry : plan.neededCounts().entrySet()) {
            if (ChefWorkScanner.countCarriedUsable(civ, entry.getKey()) < entry.getValue()) {
                return Status.FAILED;
            }
        }

        ticks++;
        civ.getLookControl().setLookAt(table.getX() + 0.5, table.getY() + 0.75, table.getZ() + 0.5, 30.0F, 30.0F);
        if (ticks == 1 || ticks % 10 == 0) {
            civ.swing(InteractionHand.MAIN_HAND);
            level.playSound(null, table, SoundEvents.WOOD_HIT, SoundSource.BLOCKS, 0.35F,
                    0.9F + level.random.nextFloat() * 0.2F);
        }
        civ.schedule().addWorkDoneTicks(1);

        if (ticks < durationTicks) {
            return Status.RUNNING;
        }

        // Assemble real live CraftingInput from carried non-rotting ingredients (consuming oldest cohorts first).
        int gridSize = plan.gridWidth() * plan.gridHeight();
        List<ItemStack> consumedGrid = new ArrayList<>(gridSize);
        for (int i = 0; i < gridSize; i++) {
            Item item = i < plan.slotItems().size() ? plan.slotItems().get(i) : Items.AIR;
            if (item == Items.AIR) {
                consumedGrid.add(ItemStack.EMPTY);
            } else {
                ItemStack one = takeOldestCarriedUnit(civ, item);
                if (one.isEmpty()) {
                    // Refund any already-taken units on unexpected failure.
                    for (ItemStack refund : consumedGrid) {
                        if (!refund.isEmpty()) {
                            giveOrDrop(level, civ, refund);
                        }
                    }
                    return Status.FAILED;
                }
                consumedGrid.add(one);
            }
        }

        CraftingInput input = CraftingInput.of(plan.gridWidth(), plan.gridHeight(), consumedGrid);
        CraftingRecipe recipe = plan.recipe().value();
        if (!recipe.matches(input, level)) {
            for (ItemStack refund : consumedGrid) {
                if (!refund.isEmpty()) {
                    giveOrDrop(level, civ, refund);
                }
            }
            return Status.FAILED;
        }

        ItemStack result = recipe.assemble(input, level.registryAccess());
        NonNullList<ItemStack> remainders = recipe.getRemainingItems(input);
        for (ItemStack rem : remainders) {
            if (!rem.isEmpty()) {
                giveOrDrop(level, civ, rem.copy());
            }
        }

        double skillLevel = civ.skills().level(CivilianSkill.CULINARY);
        boolean rolledFumble = civ.getRandom().nextDouble() < civ.currentFumbleChance(CivilianSkill.CULINARY);
        if (rolledFumble) {
            fumbled = true;
            ChefUtility.FumbleOutcome outcome = ChefUtility.pickFumbleOutcome(
                    FoodSpoilageBridge.get().isLoaded(), civ.getRandom().nextDouble());
            switch (outcome) {
                case LOWER_FRESHNESS_RIPE -> FoodSpoilageBridge.get().degradeToRipe(result);
                case LOWER_FRESHNESS_STALE -> FoodSpoilageBridge.get().degradeToStale(result);
                case CHARRED_SCRAP -> {
                    result = new ItemStack(EmpireContent.CHARRED_SCRAP.get(), Math.max(1, result.getCount()));
                    level.playSound(null, table, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.45F, 1.2F);
                }
            }
        } else {
            double dblChance = ChefUtility.doubleOutputChance(skillLevel);
            if (dblChance > 0.0 && civ.getRandom().nextDouble() < dblChance) {
                doubled = true;
                result.setCount(result.getCount() * 2);
            }
        }

        produced = result.copy();
        giveOrDrop(level, civ, result);
        scanner.recordProducedOutput(produced.getItem(), produced.getCount());
        scanner.invalidate();

        level.playSound(null, table, SoundEvents.VILLAGER_WORK_BUTCHER, SoundSource.BLOCKS, 0.5F, 1.1F);

        double skillExh = CivilianSkills.exhaustionMultiplier(skillLevel);
        civ.food().addExhaustion((float) (ChefUtility.CRAFT_EXHAUSTION
                * civ.derivedStats().activityExhaustionMultiplier() * skillExh));

        double baseXp = fumbled && produced.is(EmpireContent.CHARRED_SCRAP.get())
                ? CivilianSkills.CRAFT_FOOD_BASE_XP * CivilianSkills.FUMBLE_ATTEMPT_XP_FACTOR
                : CivilianSkills.CRAFT_FOOD_BASE_XP;
        civ.awardSkillActionXp(level, CivilianSkill.CULINARY, baseXp);
        return Status.SUCCEEDED;
    }

    @Override
    public void stop(AiContext ctx) {
    }

    @Override
    public boolean canYieldCleanly() {
        return ticks >= durationTicks;
    }

    private static ItemStack takeOldestCarriedUnit(CivilianEntity civ, Item item) {
        FoodSpoilageBridge spoilage = FoodSpoilageBridge.get();
        SimpleContainer inv = civ.inventory();
        int bestSlot = -1;
        long bestAge = -1L;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item) && spoilage.usableNonRottingCount(st) > 0) {
                long age = spoilage.oldestNonRottingAgeTicks(st);
                if (age > bestAge) {
                    bestAge = age;
                    bestSlot = i;
                }
            }
        }
        ItemStack main = civ.getMainHandItem();
        boolean takeFromMain = false;
        if (!main.isEmpty() && !civ.isUsingItem() && main.is(item) && spoilage.usableNonRottingCount(main) > 0) {
            long age = spoilage.oldestNonRottingAgeTicks(main);
            if (age > bestAge) {
                takeFromMain = true;
            }
        }
        if (takeFromMain) {
            spoilage.selectOldestNonRottingOnTop(main);
            ItemStack taken = main.split(1);
            if (main.isEmpty()) {
                civ.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            }
            return taken;
        }
        if (bestSlot >= 0) {
            ItemStack st = inv.getItem(bestSlot);
            spoilage.selectOldestNonRottingOnTop(st);
            ItemStack taken = st.split(1);
            if (st.isEmpty()) {
                inv.setItem(bestSlot, ItemStack.EMPTY);
            }
            return taken;
        }
        return ItemStack.EMPTY;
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
