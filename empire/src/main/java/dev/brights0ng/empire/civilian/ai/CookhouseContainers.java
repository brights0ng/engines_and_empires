// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.function.Predicate;

import javax.annotation.Nullable;

import dev.brights0ng.empire.EmpireContent;
import dev.brights0ng.empire.cook.FoodSpoilageBridge;
import dev.brights0ng.empire.region.CookhouseRegionScanner;
import dev.brights0ng.paradynelib.services.TemperatureProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

/**
 * Container, cooler (Ice Chest &amp; Cold Sweat Icebox), cooking-station (Smoker &amp; Furnace), fuel, and temperature
 * helpers for {@code Occupation.CHEF}. Uses vanilla/NeoForge interfaces and block tags only (zero optional-mod imports).
 */
public final class CookhouseContainers {

    /** Slot index of coolant/ice fuel in both Simple Spoilage Ice Chests and Cold Sweat Iceboxes. */
    public static final int COOLER_ICE_SLOT = 0;
    /** First food slot index in both Simple Spoilage Ice Chests and Cold Sweat Iceboxes. */
    public static final int COOLER_FIRST_FOOD_SLOT = 1;

    /** Vanilla AbstractFurnaceBlockEntity slot indices. */
    public static final int FURNACE_INPUT_SLOT = 0;
    public static final int FURNACE_FUEL_SLOT = 1;
    public static final int FURNACE_OUTPUT_SLOT = 2;

    /** Target coolant count a Chef tries to maintain in each cooler's ice slot. */
    public static final int COOLER_TARGET_COOLANT = 32;
    /** Coolant count at or below which a Chef proactively refills a cooler. */
    public static final int COOLER_LOW_COOLANT = 8;

    /** Target fuel count a Chef tries to maintain in each Smoker/Furnace fuel slot. */
    public static final int STATION_TARGET_FUEL = 16;
    /** Fuel count at or below which a Chef proactively tops up a cooking station. */
    public static final int STATION_LOW_FUEL = 4;

    /** Returns local air + room temperature at {@code pos} in °C, or {@code Double.NaN} when unavailable. */
    public static double temperatureAt(ServerLevel level, BlockPos pos) {
        TemperatureProvider provider = TemperatureProvider.get();
        double air = provider.air(level, pos);
        if (Double.isNaN(air)) {
            return Double.NaN;
        }
        return air + provider.room(level, Vec3.atCenterOf(pos));
    }

    /**
     * True if {@code stack} is safe, sensible furnace/smoker fuel for a Chef (excludes tools, wooden bowls, and edible
     * food other than {@code empire:charred_scrap}, which is explicitly intended as 1-item fuel).
     */
    public static boolean isChefFuel(ItemStack stack, @Nullable RecipeType<?> recipeType) {
        if (stack.isEmpty() || stack.isDamageableItem()) {
            return false;
        }
        if (stack.is(EmpireContent.CHARRED_SCRAP.get())) {
            return true;
        }
        if (stack.is(Items.BOWL) || stack.is(Items.FISHING_ROD)) {
            return false;
        }
        if (stack.getFoodProperties(null) != null) {
            return false;
        }
        return stack.getBurnTime(recipeType != null ? recipeType : RecipeType.SMOKING) > 0;
    }

    /** Fuel priority score: higher is burned first ({@code charred_scrap} first, then coal/charcoal, then wood). */
    public static int fuelPriority(ItemStack stack) {
        if (stack.is(EmpireContent.CHARRED_SCRAP.get())) {
            return 1000;
        }
        if (stack.is(Items.CHARCOAL) || stack.is(Items.COAL)) {
            return 500;
        }
        if (stack.is(Items.COAL_BLOCK) || stack.is(Items.BLAZE_ROD) || stack.is(Items.DRIED_KELP_BLOCK)) {
            return 400;
        }
        return 100;
    }

    /** True if {@code stack} is accepted as coolant into the ice/fuel slot of the cooling block at {@code coolerPos}. */
    public static boolean isCoolantFor(ServerLevel level, BlockPos coolerPos, ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        BlockEntity be = level.getBlockEntity(coolerPos);
        if (be instanceof WorldlyContainer wc) {
            for (Direction dir : Direction.values()) {
                for (int slot : wc.getSlotsForFace(dir)) {
                    if (slot == COOLER_ICE_SLOT && wc.canPlaceItemThroughFace(slot, stack, dir)) {
                        return true;
                    }
                }
            }
        }
        IItemHandler whole = level.getCapability(Capabilities.ItemHandler.BLOCK, coolerPos, null);
        if (whole != null && whole.getSlots() > COOLER_ICE_SLOT && whole.isItemValid(COOLER_ICE_SLOT, stack)) {
            return true;
        }
        return FoodSpoilageBridge.get().isIceChestCoolant(stack);
    }

    /** Current coolant stack count sitting in slot 0 of {@code coolerPos} (0 if empty). */
    public static int coolerFuelCount(ServerLevel level, BlockPos coolerPos) {
        IItemHandler whole = level.getCapability(Capabilities.ItemHandler.BLOCK, coolerPos, null);
        if (whole != null && whole.getSlots() > COOLER_ICE_SLOT) {
            return whole.getStackInSlot(COOLER_ICE_SLOT).getCount();
        }
        BlockEntity be = level.getBlockEntity(coolerPos);
        if (be instanceof Container container && container.getContainerSize() > COOLER_ICE_SLOT) {
            return container.getItem(COOLER_ICE_SLOT).getCount();
        }
        return 0;
    }

    /** Inserts coolant into slot 0 of {@code coolerPos}, returning the leftover stack. */
    public static ItemStack insertCoolant(ServerLevel level, BlockPos coolerPos, ItemStack stack, boolean simulate) {
        if (stack.isEmpty() || !isCoolantFor(level, coolerPos, stack)) {
            return stack;
        }
        // Try sided capabilities first (IceChest uses UP for ice; Cold Sweat Icebox uses horizontal sides for fuel).
        for (Direction side : new Direction[] {Direction.UP, Direction.NORTH}) {
            IItemHandler sided = level.getCapability(Capabilities.ItemHandler.BLOCK, coolerPos, side);
            if (sided != null && sided.getSlots() == 1 && sided.isItemValid(0, stack)) {
                ItemStack rem = sided.insertItem(0, stack.copy(), simulate);
                if (rem.getCount() < stack.getCount()) {
                    return rem;
                }
            }
        }
        IItemHandler whole = level.getCapability(Capabilities.ItemHandler.BLOCK, coolerPos, null);
        if (whole != null && whole.getSlots() > COOLER_ICE_SLOT && whole.isItemValid(COOLER_ICE_SLOT, stack)) {
            return whole.insertItem(COOLER_ICE_SLOT, stack.copy(), simulate);
        }
        BlockEntity be = level.getBlockEntity(coolerPos);
        if (be instanceof Container container && container.getContainerSize() > COOLER_ICE_SLOT) {
            ItemStack cur = container.getItem(COOLER_ICE_SLOT);
            if (cur.isEmpty()) {
                int move = Math.min(stack.getCount(), Math.min(stack.getMaxStackSize(), container.getMaxStackSize()));
                if (!simulate) {
                    container.setItem(COOLER_ICE_SLOT, stack.copyWithCount(move));
                    container.setChanged();
                }
                return move >= stack.getCount() ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - move);
            } else if (ItemStack.isSameItemSameComponents(cur, stack)) {
                int cap = Math.min(cur.getMaxStackSize(), container.getMaxStackSize());
                int move = Math.min(stack.getCount(), Math.max(0, cap - cur.getCount()));
                if (move > 0) {
                    if (!simulate) {
                        cur.grow(move);
                        container.setChanged();
                    }
                    return move >= stack.getCount() ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - move);
                }
            }
        }
        return stack;
    }

    /** Inserts food ONLY into food slots (1..9) of a cooling block, never slot 0 (and never charred scrap). */
    public static ItemStack insertFoodIntoCooler(ServerLevel level, BlockPos coolerPos, ItemStack stack, boolean simulate) {
        if (stack.isEmpty() || stack.getFoodProperties(null) == null || stack.is(EmpireContent.CHARRED_SCRAP.get())) {
            return stack;
        }
        IItemHandler whole = level.getCapability(Capabilities.ItemHandler.BLOCK, coolerPos, null);
        if (whole != null && whole.getSlots() > COOLER_FIRST_FOOD_SLOT) {
            ItemStack remaining = stack.copy();
            // Pass 1: stack onto existing matching slots 1..end.
            for (int slot = COOLER_FIRST_FOOD_SLOT; slot < whole.getSlots() && !remaining.isEmpty(); slot++) {
                ItemStack existing = whole.getStackInSlot(slot);
                if (!existing.isEmpty() && ItemStack.isSameItemSameComponents(existing, remaining)) {
                    remaining = whole.insertItem(slot, remaining, simulate);
                }
            }
            // Pass 2: empty slots 1..end.
            for (int slot = COOLER_FIRST_FOOD_SLOT; slot < whole.getSlots() && !remaining.isEmpty(); slot++) {
                if (whole.getStackInSlot(slot).isEmpty()) {
                    remaining = whole.insertItem(slot, remaining, simulate);
                }
            }
            return remaining;
        }
        return stack;
    }

    /** True if {@code pos} (cooling block OR regular storage block) can accept at least 1 unit of {@code sample}. */
    public static boolean canStoreItem(ServerLevel level, BlockPos pos, ItemStack sample) {
        if (sample.isEmpty() || !level.hasChunkAt(pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (CookhouseRegionScanner.isCoolingBlock(state)) {
            if (sample.getFoodProperties(null) == null || sample.is(EmpireContent.CHARRED_SCRAP.get())) {
                return false;
            }
            return insertFoodIntoCooler(level, pos, sample.copyWithCount(1), true).isEmpty();
        }
        IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
        return handler != null && TransferItemsAction.canInsertAny(handler, sample);
    }

    /** Deposits {@code stack} into {@code pos} (respecting cooler food slots vs regular storage), returning leftover. */
    public static ItemStack storeItem(ServerLevel level, BlockPos pos, ItemStack stack, boolean simulate) {
        if (stack.isEmpty() || !level.hasChunkAt(pos)) {
            return stack;
        }
        BlockState state = level.getBlockState(pos);
        if (CookhouseRegionScanner.isCoolingBlock(state)) {
            return insertFoodIntoCooler(level, pos, stack, simulate);
        }
        IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
        if (handler == null) {
            return stack;
        }
        return ItemHandlerHelper.insertItemStacked(handler, stack.copy(), simulate);
    }

    /**
     * First slot index readable for ingredients/items in {@code pos}: skips slot 0 (coolant) on cooling blocks so a
     * Chef never pulls ice out of a cooler's ice slot when gathering ingredients or restocking another cooler.
     */
    public static int firstReadableSlot(ServerLevel level, BlockPos pos) {
        if (level.hasChunkAt(pos) && CookhouseRegionScanner.isCoolingBlock(level.getBlockState(pos))) {
            return COOLER_FIRST_FOOD_SLOT;
        }
        return 0;
    }

    /**
     * Extracts up to {@code maxCount} non-rotting units matching {@code filter} from {@code storagePos}, always
     * pulling the oldest non-rotting stack &amp; cohort first via {@link FoodSpoilageBridge}.
     */
    public static ItemStack extractOldestNonRotting(ServerLevel level, BlockPos storagePos,
                                                    Predicate<ItemStack> filter, int maxCount) {
        if (maxCount <= 0 || !level.hasChunkAt(storagePos)) {
            return ItemStack.EMPTY;
        }
        IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, storagePos, null);
        if (handler == null) {
            return ItemStack.EMPTY;
        }
        int startSlot = firstReadableSlot(level, storagePos);
        FoodSpoilageBridge spoilage = FoodSpoilageBridge.get();

        // Find the slot holding the oldest usable non-rotting matching stack.
        int bestSlot = -1;
        long bestAge = -1L;
        for (int slot = startSlot; slot < handler.getSlots(); slot++) {
            ItemStack st = handler.getStackInSlot(slot);
            if (st.isEmpty() || !filter.test(st)) {
                continue;
            }
            int usable = spoilage.usableNonRottingCount(st);
            if (usable <= 0) {
                continue;
            }
            long age = spoilage.oldestNonRottingAgeTicks(st);
            if (age > bestAge) {
                bestAge = age;
                bestSlot = slot;
            }
        }
        if (bestSlot < 0) {
            return ItemStack.EMPTY;
        }

        ItemStack slotStack = handler.getStackInSlot(bestSlot);
        int cohortAvail = spoilage.selectOldestNonRottingOnTop(slotStack);
        int toTake = Math.min(maxCount, Math.max(0, cohortAvail));
        if (toTake <= 0) {
            return ItemStack.EMPTY;
        }
        return handler.extractItem(bestSlot, toTake, false);
    }

    /** Extracts up to {@code maxCount} units of a specific {@link Item} (oldest non-rotting first). */
    public static ItemStack extractOldestNonRottingItem(ServerLevel level, BlockPos storagePos, Item item, int maxCount) {
        return extractOldestNonRotting(level, storagePos, st -> st.is(item), maxCount);
    }

    /** Plays an open/close sound &amp; lid event for chests/barrels/ice-chests/iceboxes when a Chef accesses them. */
    public static void signalStorageOpen(ServerLevel level, BlockPos pos, boolean open) {
        if (!level.hasChunkAt(pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof ChestBlockEntity) {
            level.blockEvent(pos, state.getBlock(), 1, open ? 1 : 0);
            level.playSound(null, pos, open ? SoundEvents.CHEST_OPEN : SoundEvents.CHEST_CLOSE,
                    SoundSource.BLOCKS, 0.35F, level.random.nextFloat() * 0.1F + 0.9F);
        } else if (state.getBlock() instanceof BarrelBlock || CookhouseRegionScanner.isCoolingBlock(state)) {
            level.playSound(null, pos, open ? SoundEvents.BARREL_OPEN : SoundEvents.BARREL_CLOSE,
                    SoundSource.BLOCKS, 0.35F, level.random.nextFloat() * 0.1F + 0.9F);
        }
    }

    /** Returns the recipe type of a vanilla cooking block entity ({@code SMOKING} or {@code SMELTING}), or {@code null}. */
    @Nullable
    public static RecipeType<net.minecraft.world.item.crafting.AbstractCookingRecipe> vanillaCookingRecipeType(BlockEntity be) {
        if (be instanceof net.minecraft.world.level.block.entity.SmokerBlockEntity) {
            @SuppressWarnings("unchecked")
            RecipeType<net.minecraft.world.item.crafting.AbstractCookingRecipe> t =
                    (RecipeType<net.minecraft.world.item.crafting.AbstractCookingRecipe>) (RecipeType<?>) RecipeType.SMOKING;
            return t;
        }
        if (be instanceof net.minecraft.world.level.block.entity.FurnaceBlockEntity) {
            @SuppressWarnings("unchecked")
            RecipeType<net.minecraft.world.item.crafting.AbstractCookingRecipe> t =
                    (RecipeType<net.minecraft.world.item.crafting.AbstractCookingRecipe>) (RecipeType<?>) RecipeType.SMELTING;
            return t;
        }
        return null;
    }

    /** True if {@code furnace} currently has an item ready to collect in slot 2. */
    public static boolean hasStationOutput(AbstractFurnaceBlockEntity furnace) {
        return !furnace.getItem(FURNACE_OUTPUT_SLOT).isEmpty();
    }

    private CookhouseContainers() {
    }
}
