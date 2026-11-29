// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nullable;

import dev.brights0ng.empire.EmpireContent;
import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.cook.FoodSpoilageBridge;
import dev.brights0ng.empire.data.EmpireRecord;
import dev.brights0ng.empire.data.RegionRecord;
import dev.brights0ng.empire.data.WorkAssignment;
import dev.brights0ng.empire.region.CookhouseRegionScanner;
import dev.brights0ng.empire.rules.ChefUtility;
import dev.brights0ng.empire.rules.Occupation;
import dev.brights0ng.empire.rules.RegionType;
import it.unimi.dsi.fastutil.longs.LongIterator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;

/**
 * Cached live scanner and vanilla recipe planner for a {@link RegionType#COOKHOUSE} workplace (Bright, 2026-11-28).
 *
 * <p>Scans only valid rooms of the assigned cookhouse:
 * <ul>
 *   <li>Vanilla cooking stations ({@link SmokerBlockEntity}, {@link FurnaceBlockEntity}) inside valid {@code KITCHEN}
 *       rooms — tracks ready outputs, fuel levels, lit status, and live {@code SMOKING}/{@code SMELTING} food plans.</li>
 *   <li>Crafting stations ({@code minecraft:crafting_table}) inside valid rooms — plans real live
 *       {@code RecipeType.CRAFTING} food recipes from {@link net.minecraft.world.item.crafting.RecipeManager}.</li>
 *   <li>Cooling blocks ({@code simple_spoilage:ice_chest}, {@code cold_sweat:icebox}) and regular storage blocks sorted
 *       by preference: coolers first (cellars before others), then lowest local temperature chests/barrels/vaults.</li>
 *   <li>Prioritizes highest hunger-filling dishes using the oldest non-rotting ingredients (skipping rotting stacks).</li>
 * </ul>
 */
public final class ChefWorkScanner {

    private static final int CACHE_TTL_TICKS = 20;
    private static final int MAX_STATION_LOAD_BATCH = 8;

    public record StorageEntry(BlockPos pos, boolean cooler, boolean inCellar, double tempC) {
    }

    public record StationEntry(BlockPos pos, boolean smoker, int inputCount, int fuelCount, int outputCount,
                               boolean lit, @Nullable Item currentInputItem) {
    }

    /** Planned vanilla smoking or smelting load for one station. */
    public record CookingPlan(BlockPos stationPos, boolean smoker, Item inputItem, int batchCount,
                              Item outputItem, int outputNutrition, float outputSaturation,
                              long oldestIngredientAge) {
    }

    /** Planned live vanilla Crafting Table recipe execution with concrete resolved ingredient items. */
    public record CraftingPlan(BlockPos tablePos, RecipeHolder<CraftingRecipe> recipe, int gridWidth, int gridHeight,
                               List<Item> slotItems, Map<Item, Integer> neededCounts,
                               Item outputItem, int outputCount, int outputNutrition, float outputSaturation,
                               long oldestIngredientAge) {
    }

    public record CookhouseSnapshot(
            @Nullable RegionRecord cookhouse,
            List<StationEntry> stations,
            List<BlockPos> craftingTables,
            List<StorageEntry> coolers,
            List<StorageEntry> regularStorage,
            List<StorageEntry> allStorageByColdness,
            List<ItemEntity> strayDrops,
            @Nullable CookingPlan bestCookingPlan,
            @Nullable CraftingPlan bestCraftingPlan,
            int readyOutputTotal,
            int emptyFuelStations,
            int lowFuelStations,
            int emptyCoolers,
            int lowCoolers,
            boolean anyStationLit,
            boolean hasFuelAvailable,
            boolean hasCoolantAvailable
    ) {
        public static final CookhouseSnapshot INVALID = new CookhouseSnapshot(
                null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                null, null, 0, 0, 0, 0, 0, false, false, false);

        public boolean valid() {
            return cookhouse != null && cookhouse.valid();
        }
    }

    private long cachedAtTick = Long.MIN_VALUE;
    private long cachedRegionRevision = Long.MIN_VALUE;
    private CookhouseSnapshot cached = CookhouseSnapshot.INVALID;

    /**
     * Tracks items produced by this Chef during the shift (collected from stations, crafted at a crafting table, or
     * charred scrap) so finished cookhouse work output is always stored into coolers/cold storage while personal lunch
     * meals handed to the citizen remain untouched in pockets.
     */
    private final Map<Item, Integer> producedOutputsToStore = new HashMap<>();

    public void invalidate() {
        cachedAtTick = Long.MIN_VALUE;
    }

    /** Records newly cooked/crafted output items that should be deposited into coolers / cold storage. */
    public void recordProducedOutput(Item item, int count) {
        if (item == null || count <= 0) {
            return;
        }
        producedOutputsToStore.merge(item, count, Integer::sum);
    }

    /** Decrements pending work output tracking after depositing {@code count} of {@code item}. */
    public void markStoredOutput(Item item, int count) {
        if (item == null || count <= 0) {
            return;
        }
        int cur = producedOutputsToStore.getOrDefault(item, 0);
        if (cur <= count) {
            producedOutputsToStore.remove(item);
        } else {
            producedOutputsToStore.put(item, cur - count);
        }
    }

    /** Returns how many units of each item currently in the chef's pockets should be stored into cold storage. */
    public Map<Item, Integer> computeOutputsToStore(CivilianEntity civ) {
        Map<Item, Integer> carried = countCarriedItems(civ);
        Map<Item, Integer> out = new LinkedHashMap<>();
        // Always store charred scrap and any tracked produced cooked food currently present in pockets.
        int scrap = carried.getOrDefault(EmpireContent.CHARRED_SCRAP.get(), 0);
        if (scrap > 0) {
            out.put(EmpireContent.CHARRED_SCRAP.get(), scrap);
        }
        List<Item> staleKeys = null;
        for (Map.Entry<Item, Integer> entry : producedOutputsToStore.entrySet()) {
            int have = carried.getOrDefault(entry.getKey(), 0);
            int toStore = Math.min(have, entry.getValue());
            if (toStore > 0) {
                out.merge(entry.getKey(), toStore, Math::max);
            } else {
                if (staleKeys == null) {
                    staleKeys = new ArrayList<>();
                }
                staleKeys.add(entry.getKey());
            }
        }
        if (staleKeys != null) {
            for (Item k : staleKeys) {
                producedOutputsToStore.remove(k);
            }
        }
        return out;
    }

    /**
     * Computes all work items to stow at end of shift: tracked produced outputs, charred scrap, raw cookable
     * ingredients, fuels, and coolants — leaving personal cooked lunch meals untouched in pockets.
     */
    public Map<Item, Integer> computeEndShiftStowCounts(ServerLevel level, CivilianEntity civ) {
        Map<Item, Integer> out = new LinkedHashMap<>(computeOutputsToStore(civ));
        Map<Item, Integer> carried = countCarriedItems(civ);
        for (Map.Entry<Item, Integer> entry : carried.entrySet()) {
            Item item = entry.getKey();
            int count = entry.getValue();
            if (count <= 0) {
                continue;
            }
            ItemStack sample = new ItemStack(item);
            boolean isScrap = item == EmpireContent.CHARRED_SCRAP.get();
            boolean isCoolant = FoodSpoilageBridge.get().isIceChestCoolant(sample);
            boolean isFuel = CookhouseContainers.isChefFuel(sample, RecipeType.SMOKING);
            boolean isRawFood = FarmCrops.isRawFarmProduceFood(sample) || FishingItems.isRawFishFood(sample)
                    || isRawCookableIngredient(level, sample);
            boolean isNonFoodIngredient = sample.getFoodProperties(null) == null
                    && !sample.isDamageableItem()
                    && (item == Items.WHEAT || item == Items.SUGAR || item == Items.EGG || item == Items.BOWL
                            || item == Items.COCOA_BEANS || item == Items.PUMPKIN || item == Items.BROWN_MUSHROOM
                            || item == Items.RED_MUSHROOM || item == Items.BUCKET || item == Items.MILK_BUCKET
                            || item == Items.GLASS_BOTTLE);
            if (isScrap || isCoolant || isFuel || isRawFood || isNonFoodIngredient) {
                out.put(item, count);
            }
        }
        return out;
    }

    /** Scans (or returns a short-lived cached snapshot of) the chef's assigned {@code COOKHOUSE}. */
    public CookhouseSnapshot scan(AiContext ctx) {
        RegionRecord cookhouse = resolveValidCookhouse(ctx);
        if (cookhouse == null) {
            cached = CookhouseSnapshot.INVALID;
            return cached;
        }
        long now = ctx.level().getGameTime();
        if (cached.cookhouse() == cookhouse
                && cachedRegionRevision == cookhouse.revision()
                && now - cachedAtTick < CACHE_TTL_TICKS) {
            return cached;
        }
        cached = buildSnapshot(ctx, cookhouse);
        cachedAtTick = now;
        cachedRegionRevision = cookhouse.revision();
        return cached;
    }

    @Nullable
    public static RegionRecord resolveValidCookhouse(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        WorkAssignment work = civ.workAssignment();
        EmpireRecord empire = ctx.empire();
        if (work == null || !work.isOccupation() || work.occupation() != Occupation.CHEF
                || work.workplaceRegionId() == null || empire == null) {
            return null;
        }
        RegionRecord region = ctx.data().region(work.workplaceRegionId());
        if (region == null || !region.valid() || region.type() != RegionType.COOKHOUSE
                || !region.empireId().equals(empire.id())) {
            return null;
        }
        return region;
    }

    private CookhouseSnapshot buildSnapshot(AiContext ctx, RegionRecord cookhouse) {
        ServerLevel level = ctx.level();
        CivilianEntity civ = ctx.civilian();

        List<StationEntry> stations = new ArrayList<>();
        List<BlockPos> craftingTables = new ArrayList<>();
        List<StorageEntry> coolers = new ArrayList<>();
        List<StorageEntry> regularStorage = new ArrayList<>();
        Set<Long> seenStorage = new HashSet<>();

        int readyOutputTotal = 0;
        int emptyFuelStations = 0;
        int lowFuelStations = 0;
        int emptyCoolers = 0;
        int lowCoolers = 0;
        boolean anyStationLit = false;

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (RegionRecord.RoomRecord room : cookhouse.rooms()) {
            if (!room.isValid()) {
                continue;
            }
            boolean inCellar = room.isCellar();
            boolean inKitchen = room.isKitchen();
            LongIterator it = room.blocks().iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                cursor.set(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key));
                if (!level.hasChunkAt(cursor)) {
                    continue;
                }
                BlockState state = level.getBlockState(cursor);
                BlockPos imm = cursor.immutable();

                if (inKitchen && CookhouseRegionScanner.isCookingBlock(state)) {
                    BlockEntity be = level.getBlockEntity(imm);
                    if (be instanceof SmokerBlockEntity || be instanceof FurnaceBlockEntity) {
                        AbstractFurnaceBlockEntity furnace = (AbstractFurnaceBlockEntity) be;
                        boolean smoker = be instanceof SmokerBlockEntity;
                        ItemStack inStack = furnace.getItem(CookhouseContainers.FURNACE_INPUT_SLOT);
                        ItemStack fuelStack = furnace.getItem(CookhouseContainers.FURNACE_FUEL_SLOT);
                        ItemStack outStack = furnace.getItem(CookhouseContainers.FURNACE_OUTPUT_SLOT);
                        boolean lit = state.hasProperty(BlockStateProperties.LIT)
                                && state.getValue(BlockStateProperties.LIT);
                        if (lit) {
                            anyStationLit = true;
                        }
                        readyOutputTotal += outStack.getCount();
                        if (fuelStack.isEmpty() && !lit) {
                            emptyFuelStations++;
                        } else if (fuelStack.getCount() <= CookhouseContainers.STATION_LOW_FUEL) {
                            lowFuelStations++;
                        }
                        stations.add(new StationEntry(
                                imm, smoker, inStack.getCount(), fuelStack.getCount(), outStack.getCount(),
                                lit, inStack.isEmpty() ? null : inStack.getItem()));
                    }
                } else if (CookhouseRegionScanner.isCraftingBlock(state)) {
                    craftingTables.add(imm);
                }

                if (CookhouseRegionScanner.isStorageOrCoolingBlock(state) && seenStorage.add(key)) {
                    boolean cooler = CookhouseRegionScanner.isCoolingBlock(state);
                    double tempC = CookhouseContainers.temperatureAt(level, imm);
                    StorageEntry entry = new StorageEntry(imm, cooler, inCellar, tempC);
                    if (cooler) {
                        coolers.add(entry);
                        int ice = CookhouseContainers.coolerFuelCount(level, imm);
                        if (ice <= 0) {
                            emptyCoolers++;
                        } else if (ice <= CookhouseContainers.COOLER_LOW_COOLANT) {
                            lowCoolers++;
                        }
                    } else {
                        regularStorage.add(entry);
                    }
                }
            }
        }

        // Sort coolers: valid CELLAR first, then lowest temperature, then closest to chef.
        Comparator<StorageEntry> coldFirst = (a, b) -> {
            if (a.cooler() != b.cooler()) {
                return a.cooler() ? -1 : 1;
            }
            boolean aFinite = Double.isFinite(a.tempC());
            boolean bFinite = Double.isFinite(b.tempC());
            if (!a.cooler() && aFinite && bFinite && Math.abs(a.tempC() - b.tempC()) > 0.5) {
                return Double.compare(a.tempC(), b.tempC());
            }
            if (a.inCellar() != b.inCellar()) {
                return a.inCellar() ? -1 : 1;
            }
            if (aFinite && bFinite && Math.abs(a.tempC() - b.tempC()) > 0.5) {
                return Double.compare(a.tempC(), b.tempC());
            }
            return Double.compare(a.pos().distSqr(civ.blockPosition()), b.pos().distSqr(civ.blockPosition()));
        };
        coolers.sort(coldFirst);
        regularStorage.sort(coldFirst);

        List<StorageEntry> allByColdness = new ArrayList<>(coolers.size() + regularStorage.size());
        allByColdness.addAll(coolers);
        allByColdness.addAll(regularStorage);

        // Build aggregate non-rotting item availability across cookhouse storage + chef pockets.
        Map<Item, Integer> availableCounts = new HashMap<>();
        Map<Item, Long> oldestAgeByItem = new HashMap<>();
        boolean hasFuelAvailable = false;
        boolean hasCoolantAvailable = false;

        FoodSpoilageBridge spoilage = FoodSpoilageBridge.get();
        // Scan all cookhouse storage (regular + coolers' food slots).
        for (StorageEntry entry : allByColdness) {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, entry.pos(), null);
            if (handler == null) {
                continue;
            }
            int startSlot = entry.cooler() ? CookhouseContainers.COOLER_FIRST_FOOD_SLOT : 0;
            for (int slot = startSlot; slot < handler.getSlots(); slot++) {
                ItemStack st = handler.getStackInSlot(slot);
                if (st.isEmpty()) {
                    continue;
                }
                if (!entry.cooler()) {
                    if (!hasFuelAvailable && CookhouseContainers.isChefFuel(st, RecipeType.SMOKING)) {
                        hasFuelAvailable = true;
                    }
                    if (!hasCoolantAvailable && spoilage.isIceChestCoolant(st)) {
                        hasCoolantAvailable = true;
                    }
                }
                int usable = spoilage.usableNonRottingCount(st);
                if (usable <= 0) {
                    continue;
                }
                long age = spoilage.oldestNonRottingAgeTicks(st);
                availableCounts.merge(st.getItem(), usable, Integer::sum);
                oldestAgeByItem.merge(st.getItem(), Math.max(0L, age), Math::max);
            }
        }
        // Also scan chef's carried pockets & main hand for fuels/coolants/usable ingredients.
        SimpleContainer inv = civ.inventory();
        for (int slot = 0; slot < inv.getContainerSize(); slot++) {
            ItemStack st = inv.getItem(slot);
            if (st.isEmpty()) {
                continue;
            }
            if (!hasFuelAvailable && CookhouseContainers.isChefFuel(st, RecipeType.SMOKING)) {
                hasFuelAvailable = true;
            }
            if (!hasCoolantAvailable && spoilage.isIceChestCoolant(st)) {
                hasCoolantAvailable = true;
            }
            int usable = spoilage.usableNonRottingCount(st);
            if (usable > 0) {
                long age = spoilage.oldestNonRottingAgeTicks(st);
                availableCounts.merge(st.getItem(), usable, Integer::sum);
                oldestAgeByItem.merge(st.getItem(), Math.max(0L, age), Math::max);
            }
        }
        ItemStack main = civ.getMainHandItem();
        if (!main.isEmpty() && !civ.isUsingItem()) {
            if (!hasFuelAvailable && CookhouseContainers.isChefFuel(main, RecipeType.SMOKING)) {
                hasFuelAvailable = true;
            }
            if (!hasCoolantAvailable && spoilage.isIceChestCoolant(main)) {
                hasCoolantAvailable = true;
            }
            int usable = spoilage.usableNonRottingCount(main);
            if (usable > 0) {
                long age = spoilage.oldestNonRottingAgeTicks(main);
                availableCounts.merge(main.getItem(), usable, Integer::sum);
                oldestAgeByItem.merge(main.getItem(), Math.max(0L, age), Math::max);
            }
        }

        // Plan best live smoking/smelting job and best live crafting-table job.
        CookingPlan bestCooking = planBestCooking(level, stations, availableCounts, oldestAgeByItem, hasFuelAvailable);
        CraftingPlan bestCrafting = planBestCrafting(level, craftingTables, civ.blockPosition(), availableCounts, oldestAgeByItem);

        // Scan stray floor drops inside the cookhouse bounding box.
        List<ItemEntity> strayDrops = scanStrayDrops(level, cookhouse);

        return new CookhouseSnapshot(
                cookhouse,
                List.copyOf(stations),
                List.copyOf(craftingTables),
                List.copyOf(coolers),
                List.copyOf(regularStorage),
                List.copyOf(allByColdness),
                List.copyOf(strayDrops),
                bestCooking,
                bestCrafting,
                readyOutputTotal,
                emptyFuelStations,
                lowFuelStations,
                emptyCoolers,
                lowCoolers,
                anyStationLit,
                hasFuelAvailable,
                hasCoolantAvailable
        );
    }

    @Nullable
    private static CookingPlan planBestCooking(ServerLevel level, List<StationEntry> stations,
                                               Map<Item, Integer> availableCounts,
                                               Map<Item, Long> oldestAgeByItem,
                                               boolean hasFuelAvailable) {
        if (stations.isEmpty() || availableCounts.isEmpty()) {
            return null;
        }
        CookingPlan best = null;
        // Prefer smokers before furnaces when tying on recipe priority (smokers cook 2x faster).
        List<StationEntry> ordered = new ArrayList<>(stations);
        ordered.sort((a, b) -> Boolean.compare(b.smoker(), a.smoker()));

        for (StationEntry st : ordered) {
            // Skip stations that already have a full batch loaded or have no fuel (and no fuel anywhere).
            if (st.inputCount() >= MAX_STATION_LOAD_BATCH) {
                continue;
            }
            if (st.fuelCount() <= 0 && !st.lit() && !hasFuelAvailable) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(st.pos());
            RecipeType<AbstractCookingRecipe> recipeType = CookhouseContainers.vanillaCookingRecipeType(be);
            if (recipeType == null) {
                continue;
            }
            for (Map.Entry<Item, Integer> avail : availableCounts.entrySet()) {
                Item inputItem = avail.getKey();
                int count = avail.getValue();
                if (count <= 0) {
                    continue;
                }
                // If station already has an item in slot 0, only top up with the SAME item.
                if (st.currentInputItem() != null && st.currentInputItem() != inputItem) {
                    continue;
                }
                ItemStack probe = new ItemStack(inputItem);
                if (isDisallowedChefIngredient(probe)) {
                    continue;
                }
                var match = level.getRecipeManager().getRecipeFor(recipeType, new SingleRecipeInput(probe), level);
                if (match.isEmpty()) {
                    continue;
                }
                ItemStack result = match.get().value().getResultItem(level.registryAccess());
                if (!isValidChefFoodOutput(result) || result.is(inputItem)) {
                    continue;
                }
                FoodProperties food = result.getFoodProperties(null);
                if (food == null) {
                    continue;
                }
                int spaceInSlot = Math.max(0, Math.min(MAX_STATION_LOAD_BATCH, inputItem.getDefaultMaxStackSize()) - st.inputCount());
                int batch = Math.min(count, spaceInSlot);
                if (batch <= 0) {
                    continue;
                }
                long oldestAge = oldestAgeByItem.getOrDefault(inputItem, 0L);
                CookingPlan candidate = new CookingPlan(
                        st.pos(), st.smoker(), inputItem, batch,
                        result.getItem(), food.nutrition(), food.saturation(), oldestAge);
                if (best == null || isBetterCookingPlan(candidate, best)) {
                    best = candidate;
                }
            }
        }
        return best;
    }

    private static boolean isBetterCookingPlan(CookingPlan cand, CookingPlan cur) {
        int cmp = ChefUtility.compareRecipePriority(
                cand.outputNutrition(), cand.outputSaturation(), cand.oldestIngredientAge(),
                cur.outputNutrition(), cur.outputSaturation(), cur.oldestIngredientAge());
        if (cmp != 0) {
            return cmp < 0;
        }
        // Tie-break: prefer smokers over furnaces.
        if (cand.smoker() != cur.smoker()) {
            return cand.smoker();
        }
        return false;
    }

    @Nullable
    private static CraftingPlan planBestCrafting(ServerLevel level, List<BlockPos> craftingTables, BlockPos chefPos,
                                                 Map<Item, Integer> availableCounts,
                                                 Map<Item, Long> oldestAgeByItem) {
        if (craftingTables.isEmpty() || availableCounts.isEmpty()) {
            return null;
        }
        BlockPos nearestTable = craftingTables.get(0);
        double bestDistSq = nearestTable.distSqr(chefPos);
        for (int i = 1; i < craftingTables.size(); i++) {
            double d2 = craftingTables.get(i).distSqr(chefPos);
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                nearestTable = craftingTables.get(i);
            }
        }

        // Pre-sort available items oldest-first so multi-option ingredients (e.g. tags) pick the oldest non-rotting item.
        List<Item> availableItemsOldestFirst = new ArrayList<>(availableCounts.keySet());
        availableItemsOldestFirst.sort((a, b) -> Long.compare(
                oldestAgeByItem.getOrDefault(b, 0L), oldestAgeByItem.getOrDefault(a, 0L)));

        CraftingPlan best = null;
        for (RecipeHolder<CraftingRecipe> holder : level.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            CraftingRecipe recipe = holder.value();
            if (recipe.isSpecial()) {
                continue;
            }
            ItemStack preview = recipe.getResultItem(level.registryAccess());
            if (!isValidChefFoodOutput(preview)) {
                continue;
            }
            FoodProperties outFood = preview.getFoodProperties(null);
            if (outFood == null) {
                continue;
            }
            NonNullList<Ingredient> ingredients = recipe.getIngredients();
            if (ingredients.isEmpty()) {
                continue;
            }

            // Try to satisfy every non-empty ingredient slot from available non-rotting items.
            Map<Item, Integer> remaining = new HashMap<>(availableCounts);
            Map<Item, Integer> needed = new LinkedHashMap<>();
            List<Item> slotItems = new ArrayList<>(ingredients.size());
            boolean possible = true;
            long maxIngredientAge = 0L;
            int maxSingleInputNutrition = 0;

            for (Ingredient ing : ingredients) {
                if (ing.isEmpty()) {
                    slotItems.add(Items.AIR);
                    continue;
                }
                Item matched = null;
                for (Item item : availableItemsOldestFirst) {
                    if (item == preview.getItem()) {
                        continue; // Never self-consume own output.
                    }
                    int rem = remaining.getOrDefault(item, 0);
                    if (rem <= 0) {
                        continue;
                    }
                    ItemStack probe = new ItemStack(item);
                    if (isDisallowedChefIngredient(probe)) {
                        continue;
                    }
                    if (ing.test(probe)) {
                        matched = item;
                        break;
                    }
                }
                if (matched == null) {
                    possible = false;
                    break;
                }
                remaining.put(matched, remaining.get(matched) - 1);
                needed.merge(matched, 1, Integer::sum);
                slotItems.add(matched);
                maxIngredientAge = Math.max(maxIngredientAge, oldestAgeByItem.getOrDefault(matched, 0L));
                FoodProperties inFood = new ItemStack(matched).getFoodProperties(null);
                if (inFood != null && inFood.nutrition() > maxSingleInputNutrition) {
                    maxSingleInputNutrition = inFood.nutrition();
                }
            }
            if (!possible || needed.isEmpty()) {
                continue;
            }
            // Skip recipes that downgrade a higher-nutrition finished food into a lower-nutrition item.
            if (outFood.nutrition() < maxSingleInputNutrition) {
                continue;
            }

            // Verify against the real CraftingRecipe.matches(...) using actual CraftingInput dimensions!
            int w;
            int h;
            if (recipe instanceof ShapedRecipe shaped) {
                w = shaped.getWidth();
                h = shaped.getHeight();
            } else {
                w = Math.min(3, slotItems.size());
                h = (slotItems.size() + w - 1) / w;
            }
            List<ItemStack> gridStacks = new ArrayList<>(w * h);
            for (int i = 0; i < w * h; i++) {
                Item it = i < slotItems.size() ? slotItems.get(i) : Items.AIR;
                gridStacks.add(it == Items.AIR ? ItemStack.EMPTY : new ItemStack(it));
            }
            CraftingInput input = CraftingInput.of(w, h, gridStacks);
            if (!recipe.matches(input, level)) {
                continue;
            }
            ItemStack assembled = recipe.assemble(input, level.registryAccess());
            if (!isValidChefFoodOutput(assembled)) {
                continue;
            }
            FoodProperties actualFood = assembled.getFoodProperties(null);
            if (actualFood == null) {
                continue;
            }

            CraftingPlan candidate = new CraftingPlan(
                    nearestTable, holder, w, h, List.copyOf(slotItems), Map.copyOf(needed),
                    assembled.getItem(), assembled.getCount(), actualFood.nutrition(), actualFood.saturation(),
                    maxIngredientAge);
            if (best == null || ChefUtility.compareRecipePriority(
                    candidate.outputNutrition(), candidate.outputSaturation(), candidate.oldestIngredientAge(),
                    best.outputNutrition(), best.outputSaturation(), best.oldestIngredientAge()) < 0) {
                best = candidate;
            }
        }
        return best;
    }

    /** True if {@code stack} is a valid edible dish output for Chef cooking/crafting (never scrap or toxic raw items). */
    public static boolean isValidChefFoodOutput(ItemStack stack) {
        if (stack.isEmpty() || stack.getFoodProperties(null) == null) {
            return false;
        }
        return !stack.is(EmpireContent.CHARRED_SCRAP.get())
                && !stack.is(Items.ROTTEN_FLESH)
                && !stack.is(Items.PUFFERFISH)
                && !stack.is(Items.SPIDER_EYE)
                && !stack.is(Items.POISONOUS_POTATO);
    }

    /** True if {@code stack} should never be used as a cooking/crafting ingredient by a Chef. */
    public static boolean isDisallowedChefIngredient(ItemStack stack) {
        return stack.isEmpty()
                || stack.is(EmpireContent.CHARRED_SCRAP.get())
                || stack.is(Items.ROTTEN_FLESH)
                || stack.is(Items.PUFFERFISH)
                || stack.is(Items.SPIDER_EYE)
                || stack.is(Items.POISONOUS_POTATO);
    }

    private static boolean isRawCookableIngredient(ServerLevel level, ItemStack stack) {
        if (isDisallowedChefIngredient(stack)) {
            return false;
        }
        var smoke = level.getRecipeManager().getRecipeFor(RecipeType.SMOKING, new SingleRecipeInput(stack), level);
        if (smoke.isPresent() && isValidChefFoodOutput(smoke.get().value().getResultItem(level.registryAccess()))) {
            return true;
        }
        var smelt = level.getRecipeManager().getRecipeFor(RecipeType.SMELTING, new SingleRecipeInput(stack), level);
        return smelt.isPresent() && isValidChefFoodOutput(smelt.get().value().getResultItem(level.registryAccess()));
    }

    /** Finds the best storage block to deposit cooked food / work items: coolers first, then coldest chests. */
    @Nullable
    public static BlockPos findColdestDepositStorage(ServerLevel level, CookhouseSnapshot snap, Map<Item, Integer> items) {
        if (items.isEmpty()) {
            return null;
        }
        for (StorageEntry entry : snap.allStorageByColdness()) {
            for (Item item : items.keySet()) {
                if (CookhouseContainers.canStoreItem(level, entry.pos(), new ItemStack(item))) {
                    return entry.pos();
                }
            }
        }
        return null;
    }

    /** Finds a non-cooler storage block that holds burnable fuel (preferring {@code charred_scrap} first). */
    @Nullable
    public static BlockPos findFuelSourceStorage(ServerLevel level, CookhouseSnapshot snap) {
        BlockPos bestPos = null;
        int bestPriority = -1;
        for (StorageEntry entry : snap.regularStorage()) {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, entry.pos(), null);
            if (handler == null) {
                continue;
            }
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack st = handler.getStackInSlot(slot);
                if (CookhouseContainers.isChefFuel(st, RecipeType.SMOKING)) {
                    int p = CookhouseContainers.fuelPriority(st);
                    if (p > bestPriority) {
                        bestPriority = p;
                        bestPos = entry.pos();
                    }
                }
            }
        }
        return bestPos;
    }

    /** Finds a regular (non-cooler) storage block holding coolant suitable for {@code targetCooler}. */
    @Nullable
    public static BlockPos findCoolantSourceStorage(ServerLevel level, CookhouseSnapshot snap, BlockPos targetCooler) {
        for (StorageEntry entry : snap.regularStorage()) {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, entry.pos(), null);
            if (handler == null) {
                continue;
            }
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack st = handler.getStackInSlot(slot);
                if (!st.isEmpty() && CookhouseContainers.isCoolantFor(level, targetCooler, st)) {
                    return entry.pos();
                }
            }
        }
        return null;
    }

    /** Finds the cookhouse storage block holding the oldest non-rotting stack of {@code item}. */
    @Nullable
    public static BlockPos findOldestIngredientSource(ServerLevel level, CookhouseSnapshot snap, Item item) {
        FoodSpoilageBridge spoilage = FoodSpoilageBridge.get();
        BlockPos bestPos = null;
        long bestAge = -1L;
        for (StorageEntry entry : snap.allStorageByColdness()) {
            IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, entry.pos(), null);
            if (handler == null) {
                continue;
            }
            int startSlot = entry.cooler() ? CookhouseContainers.COOLER_FIRST_FOOD_SLOT : 0;
            for (int slot = startSlot; slot < handler.getSlots(); slot++) {
                ItemStack st = handler.getStackInSlot(slot);
                if (st.isEmpty() || !st.is(item)) {
                    continue;
                }
                if (spoilage.usableNonRottingCount(st) <= 0) {
                    continue;
                }
                long age = spoilage.oldestNonRottingAgeTicks(st);
                if (age > bestAge) {
                    bestAge = age;
                    bestPos = entry.pos();
                }
            }
        }
        return bestPos;
    }

    /** Counts how many units of each item are currently carried in the civilian's pockets + main hand. */
    public static Map<Item, Integer> countCarriedItems(CivilianEntity civ) {
        Map<Item, Integer> counts = new HashMap<>();
        SimpleContainer inv = civ.inventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty()) {
                counts.merge(st.getItem(), st.getCount(), Integer::sum);
            }
        }
        ItemStack main = civ.getMainHandItem();
        if (!main.isEmpty() && !civ.isUsingItem()) {
            counts.merge(main.getItem(), main.getCount(), Integer::sum);
        }
        return counts;
    }

    /** Counts usable non-rotting units of {@code item} currently carried by {@code civ}. */
    public static int countCarriedUsable(CivilianEntity civ, Item item) {
        FoodSpoilageBridge spoilage = FoodSpoilageBridge.get();
        int total = 0;
        SimpleContainer inv = civ.inventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) {
                total += spoilage.usableNonRottingCount(st);
            }
        }
        ItemStack main = civ.getMainHandItem();
        if (!main.isEmpty() && !civ.isUsingItem() && main.is(item)) {
            total += spoilage.usableNonRottingCount(main);
        }
        return total;
    }

    /** Fraction of pocket slots currently occupied (0..1). */
    public static double pocketFillFraction(CivilianEntity civ) {
        SimpleContainer inv = civ.inventory();
        int occupied = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (!inv.getItem(i).isEmpty()) {
                occupied++;
            }
        }
        return inv.getContainerSize() == 0 ? 0.0 : occupied / (double) inv.getContainerSize();
    }

    private static List<ItemEntity> scanStrayDrops(ServerLevel level, RegionRecord cookhouse) {
        if (cookhouse.blockCount() == 0) {
            return List.of();
        }
        AABB box = new AABB(
                cookhouse.minX() - 1.0, cookhouse.minY() - 1.0, cookhouse.minZ() - 1.0,
                cookhouse.maxX() + 2.0, cookhouse.maxY() + 2.0, cookhouse.maxZ() + 2.0);
        List<ItemEntity> found = level.getEntitiesOfClass(ItemEntity.class, box,
                e -> e.isAlive() && !e.getItem().isEmpty() && !e.hasPickUpDelay()
                        && cookhouse.containsBlock(e.blockPosition()));
        return found;
    }
}
