// Written by Gemini.
package dev.brights0ng.empire.gametest;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import dev.brights0ng.empire.Empire;
import dev.brights0ng.empire.EmpireContent;
import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.civilian.CivilianOccupations;
import dev.brights0ng.empire.civilian.CivilianRoster;
import dev.brights0ng.empire.civilian.CivilianSpawning;
import dev.brights0ng.empire.civilian.ai.AiContext;
import dev.brights0ng.empire.civilian.ai.ChefCollectOutputTask;
import dev.brights0ng.empire.civilian.ai.ChefCookStationTask;
import dev.brights0ng.empire.civilian.ai.ChefCraftFoodAction;
import dev.brights0ng.empire.civilian.ai.ChefCraftFoodTask;
import dev.brights0ng.empire.civilian.ai.ChefStationAction;
import dev.brights0ng.empire.civilian.ai.ChefStockCoolersTask;
import dev.brights0ng.empire.civilian.ai.ChefStockFuelTask;
import dev.brights0ng.empire.civilian.ai.ChefStoreFoodTask;
import dev.brights0ng.empire.civilian.ai.ChefWorkScanner;
import dev.brights0ng.empire.civilian.ai.CivilianAction;
import dev.brights0ng.empire.civilian.ai.CookhouseContainers;
import dev.brights0ng.empire.cook.CharredScrapItem;
import dev.brights0ng.empire.cook.FoodSpoilageBridge;
import dev.brights0ng.empire.data.EmpireRecord;
import dev.brights0ng.empire.data.EmpireSavedData;
import dev.brights0ng.empire.data.RegionRecord;
import dev.brights0ng.empire.region.CookhouseRegionScanner;
import dev.brights0ng.empire.rules.ChunkKeys;
import dev.brights0ng.empire.rules.CivilianSkill;
import dev.brights0ng.empire.rules.Occupation;
import dev.brights0ng.empire.rules.RegionOrigin;
import dev.brights0ng.empire.rules.ScheduleClock;
import dev.brights0ng.paradynelib.gametest.GameTestStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.items.IItemHandler;

/**
 * Game tests for {@link Occupation#CHEF}, {@link CharredScrapItem}, real Smoker/Furnace fueling &amp; cooking, live
 * Crafting Table vanilla recipes, Culinary doubled output &amp; rookie fumbles, cooler/cold storage priority, and
 * indoor scheduling.
 */
@GameTestHolder(Empire.MODID)
@PrefixGameTestTemplate(false)
public final class ChefJobGameTests {

    private static BlockPos mainPos(GameTestHelper helper) {
        return helper.absolutePos(new BlockPos(4, 2, 4));
    }

    private static EmpireRecord found(GameTestHelper helper, Player founder) {
        BlockPos main = mainPos(helper);
        return EmpireSavedData.of(helper.getLevel()).createEmpire(founder.getUUID(),
                ChunkKeys.pack(main.getX() >> 4, main.getZ() >> 4), main, helper.getLevel().getGameTime());
    }

    private static void disband(GameTestHelper helper, EmpireRecord empire) {
        EmpireSavedData data = EmpireSavedData.of(helper.getLevel());
        data.disbandEmpire(empire.id(), helper.getLevel().getServer());
        data.onBonfireRemoved(mainPos(helper), null);
    }

    private static BlockPos buildRoom(ServerLevel level, BlockPos origin, int innerW, int innerH, int innerD,
                                      boolean lit, List<BlockPos> placed) {
        for (int dx = -1; dx <= innerW; dx++) {
            for (int dy = -1; dy <= innerH; dy++) {
                for (int dz = -1; dz <= innerD; dz++) {
                    BlockPos p = origin.offset(dx, dy, dz);
                    boolean isShell = dx == -1 || dx == innerW || dy == -1 || dy == innerH || dz == -1 || dz == innerD;
                    BlockState state = isShell ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState();
                    level.setBlock(p, state, Block.UPDATE_ALL);
                    placed.add(p);
                }
            }
        }
        if (lit) {
            BlockPos torch = origin.offset(innerW - 1, 1, innerD - 1);
            level.setBlock(torch, Blocks.TORCH.defaultBlockState(), Block.UPDATE_ALL);
            placed.add(torch);
        }
        return origin;
    }

    private static void clearBlocks(ServerLevel level, List<BlockPos> placed) {
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        for (BlockPos pos : placed) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), flags);
        }
    }

    private static int countItemInHandler(IItemHandler handler, int startSlot, Item item) {
        int total = 0;
        for (int i = startSlot; i < handler.getSlots(); i++) {
            ItemStack st = handler.getStackInSlot(i);
            if (st.is(item)) {
                total += st.getCount();
            }
        }
        return total;
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "chef_charred_scrap", timeoutTicks = 20)
    public static void charredScrapPropertiesBurnTimeAndNotEatenByCivilians(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ItemStack scrap = new ItemStack(EmpireContent.CHARRED_SCRAP.get());

        FoodProperties food = scrap.getFoodProperties(null);
        helper.assertTrue(food != null, "charred_scrap is edible");
        helper.assertTrue(food.nutrition() == 2, "charred_scrap gives 2 nutrition (1 drumstick), got " + food.nutrition());
        boolean hasHunger15s = food.effects().stream().anyMatch(e ->
                e.effect().getEffect().equals(MobEffects.HUNGER)
                        && e.effect().getDuration() == 300
                        && e.probability() >= 1.0F);
        helper.assertTrue(hasHunger15s, "charred_scrap applies 15s (300t) Hunger");
        helper.assertTrue(scrap.getBurnTime(RecipeType.SMELTING) == 200
                        && scrap.getBurnTime(RecipeType.SMOKING) == 200,
                "charred_scrap burns for 200 ticks (1 item's cook time)");

        // Civilians never voluntarily eat charred scrap even when starving.
        CivilianEntity civ = CivilianSpawning.spawn(level, Vec3.atBottomCenterOf(mainPos(helper)), null);
        try {
            civ.setFood(2, 0.0F);
            civ.inventory().addItem(scrap.copyWithCount(4));
            helper.assertFalse(civ.hasFittingPocketFood(), "civilians refuse to eat charred scrap");
        } finally {
            civ.discard();
        }
        helper.succeed();
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "chef_smoker_pipeline", timeoutTicks = 60)
    public static void chefStocksFuelPrioritizesHighNutritionCooksInSmokerAndStoresInCooler(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> placed = new ArrayList<>();
        Player founder = helper.makeMockPlayer(GameType.SURVIVAL);
        EmpireRecord empire = found(helper, founder);
        EmpireSavedData data = EmpireSavedData.of(level);

        BlockPos kitchen = buildRoom(level, mainPos(helper).offset(4, 2, -2), 4, 2, 4, true, placed);
        BlockPos smokerPos = kitchen.offset(0, 0, 0);
        BlockPos chestPos = kitchen.offset(2, 0, 0);
        level.setBlock(smokerPos, Blocks.SMOKER.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);

        // Optional trapdoor-connected CELLAR with simple_spoilage:ice_chest when loaded (coreless).
        Optional<Block> iceChestOpt = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("simple_spoilage:ice_chest"));
        BlockPos cellar = buildRoom(level, kitchen.offset(0, -3, 0), 4, 2, 4, true, placed);
        BlockPos trapdoorPos = kitchen.offset(1, -1, 1);
        BlockPos iceChestPos = cellar.offset(1, 0, 0);
        if (iceChestOpt.isPresent()) {
            level.setBlock(trapdoorPos, Blocks.OAK_TRAPDOOR.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(iceChestPos, iceChestOpt.get().defaultBlockState(), Block.UPDATE_ALL);
        }

        CivilianEntity chef = CivilianSpawning.spawn(level, Vec3.atBottomCenterOf(kitchen.offset(1, 0, 1)), null);
        CivilianRoster.recruit(chef, empire, level);
        chef.skills().setLevel(CivilianSkill.CULINARY, 0.50); // Competent: 0% fumbles, 0% double output (deterministic).
        chef.skills().setLevel(CivilianSkill.LOGISTICS, 0.50);

        helper.runAtTickTime(4, () -> {
            try {
                var scan = CookhouseRegionScanner.scanNewCookhouse(level, data, empire, smokerPos, Direction.UP, RegionOrigin.AUTO);
                helper.assertTrue(scan.succeeded(), "cookhouse created: " + scan.failure());
                RegionRecord cookhouse = scan.region();
                data.addRegion(cookhouse);
                if (iceChestOpt.isPresent()) {
                    var addCellar = CookhouseRegionScanner.addRoom(level, data, empire, cookhouse, cellar.offset(2, -1, 2), Direction.UP);
                    helper.assertTrue(addCellar.succeeded(), "cellar added: " + addCellar.failure());
                }
                helper.assertTrue(CivilianOccupations.assign(level, data, chef, cookhouse).succeeded(), "assigned CHEF");

                // Stock kitchen chest with coal, ice (if ice chest present), raw cod (5 cooked nutrition), and raw beef (8 cooked nutrition).
                ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(chestPos);
                chest.setItem(0, new ItemStack(Items.COAL, 4));
                chest.setItem(1, new ItemStack(Items.COD, 2));
                chest.setItem(2, new ItemStack(Items.BEEF, 2));
                if (iceChestOpt.isPresent()) {
                    chest.setItem(3, new ItemStack(Items.ICE, 4));
                }

                ChefWorkScanner scanner = new ChefWorkScanner();
                AiContext ctx = new AiContext(level, chef, data, empire, level.getDayTime(), 0L,
                        ScheduleClock.mmss(10, 0));

                // 1) Stock cooler with ice if present.
                if (iceChestOpt.isPresent()) {
                    ChefStockCoolersTask coolerTask = new ChefStockCoolersTask(scanner);
                    helper.assertTrue(coolerTask.isEligible(ctx), "stock coolers eligible when ice chest empty");
                    coolerTask.start(ctx);
                    for (int t = 0; t < 200; t++) {
                        // Keep chef within reach across floors for deterministic test speed without ladder nav flake.
                        if (t == 15) {
                            chef.teleportTo(cellar.getX() + 1.5, cellar.getY(), cellar.getZ() + 1.5);
                        }
                        if (coolerTask.tick(ctx) != CivilianAction.Status.RUNNING) {
                            break;
                        }
                    }
                    coolerTask.stop(ctx);
                    helper.assertTrue(CookhouseContainers.coolerFuelCount(level, iceChestPos) > 0,
                            "chef stocked ice into cellar ice_chest slot 0");
                    chef.teleportTo(kitchen.getX() + 1.5, kitchen.getY(), kitchen.getZ() + 1.5);
                }

                // 2) Stock fuel into Smoker slot 1.
                ChefStockFuelTask fuelTask = new ChefStockFuelTask(scanner);
                helper.assertTrue(fuelTask.isEligible(ctx), "stock fuel eligible when smoker has no fuel");
                fuelTask.start(ctx);
                for (int t = 0; t < 120; t++) {
                    if (fuelTask.tick(ctx) != CivilianAction.Status.RUNNING) {
                        break;
                    }
                }
                fuelTask.stop(ctx);
                SmokerBlockEntity smoker = (SmokerBlockEntity) level.getBlockEntity(smokerPos);
                helper.assertTrue(smoker.getItem(1).is(Items.COAL) && smoker.getItem(1).getCount() > 0,
                        "chef loaded coal fuel into Smoker slot 1");

                // 3) Cook task must choose BEEF (8 cooked nutrition) over COD (5 cooked nutrition)!
                scanner.invalidate();
                ChefWorkScanner.CookhouseSnapshot snap = scanner.scan(ctx);
                helper.assertTrue(snap.bestCookingPlan() != null && snap.bestCookingPlan().inputItem() == Items.BEEF,
                        "chef prioritized BEEF (8 nutrition) over COD (5 nutrition)");

                ChefCookStationTask cookTask = new ChefCookStationTask(scanner);
                cookTask.start(ctx);
                for (int t = 0; t < 120; t++) {
                    if (cookTask.tick(ctx) != CivilianAction.Status.RUNNING) {
                        break;
                    }
                }
                cookTask.stop(ctx);
                helper.assertTrue(smoker.getItem(0).is(Items.BEEF) && smoker.getItem(0).getCount() == 2,
                        "chef loaded 2 raw beef into real Smoker slot 0");

                // Tick the real SmokerBlockEntity until at least 1 steak finishes cooking (100 ticks in Smoker).
                for (int t = 0; t < 110; t++) {
                    SmokerBlockEntity.serverTick(level, smokerPos, level.getBlockState(smokerPos), smoker);
                }
                helper.assertTrue(smoker.getItem(2).is(Items.COOKED_BEEF) && smoker.getItem(2).getCount() >= 1,
                        "real Smoker cooked beef into slot 2");

                // 4) Collect output & verify Culinary XP awarded.
                double xpBefore = chef.skills().xp(CivilianSkill.CULINARY);
                scanner.invalidate();
                ChefCollectOutputTask collectTask = new ChefCollectOutputTask(scanner);
                helper.assertTrue(collectTask.isEligible(ctx), "collect output eligible");
                collectTask.start(ctx);
                for (int t = 0; t < 80; t++) {
                    if (collectTask.tick(ctx) != CivilianAction.Status.RUNNING) {
                        break;
                    }
                }
                collectTask.stop(ctx);
                helper.assertTrue(chef.skills().xp(CivilianSkill.CULINARY) > xpBefore,
                        "collecting cooked food awarded Culinary XP");
                helper.assertTrue(ChefWorkScanner.countCarriedItems(chef).getOrDefault(Items.COOKED_BEEF, 0) >= 1,
                        "chef holds collected cooked_beef");

                // 5) Store cooked_beef: must go into cellar ice_chest when loaded, else kitchen chest!
                scanner.invalidate();
                ChefStoreFoodTask storeTask = new ChefStoreFoodTask(scanner);
                helper.assertTrue(storeTask.isEligible(ctx), "store food task eligible");
                if (iceChestOpt.isPresent()) {
                    chef.teleportTo(cellar.getX() + 1.5, cellar.getY(), cellar.getZ() + 1.5);
                }
                storeTask.start(ctx);
                for (int t = 0; t < 120; t++) {
                    if (storeTask.tick(ctx) != CivilianAction.Status.RUNNING) {
                        break;
                    }
                }
                storeTask.stop(ctx);
                if (iceChestOpt.isPresent()) {
                    IItemHandler iceHandler = level.getCapability(Capabilities.ItemHandler.BLOCK, iceChestPos, null);
                    helper.assertTrue(countItemInHandler(iceHandler, 1, Items.COOKED_BEEF) >= 1,
                            "chef prioritized storing cooked_beef in cellar ice_chest food slots");
                } else {
                    IItemHandler chestHandler = level.getCapability(Capabilities.ItemHandler.BLOCK, chestPos, null);
                    helper.assertTrue(countItemInHandler(chestHandler, 0, Items.COOKED_BEEF) >= 1,
                            "chef stored cooked_beef in kitchen chest");
                }
            } finally {
                chef.discard();
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "chef_crafting_skills", timeoutTicks = 40)
    public static void chefCraftsLiveVanillaRecipeWithDoubledOutputAndRookieFumbles(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> placed = new ArrayList<>();
        Player founder = helper.makeMockPlayer(GameType.SURVIVAL);
        EmpireRecord empire = found(helper, founder);
        EmpireSavedData data = EmpireSavedData.of(level);

        BlockPos kitchen = buildRoom(level, mainPos(helper).offset(4, 0, -2), 4, 2, 4, true, placed);
        BlockPos smokerPos = kitchen.offset(0, 0, 0);
        BlockPos tablePos = kitchen.offset(1, 0, 0);
        BlockPos chestPos = kitchen.offset(2, 0, 0);
        level.setBlock(smokerPos, Blocks.SMOKER.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(tablePos, Blocks.CRAFTING_TABLE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);

        CivilianEntity chef = CivilianSpawning.spawn(level, Vec3.atBottomCenterOf(kitchen.offset(1, 0, 1)), null);
        CivilianRoster.recruit(chef, empire, level);

        helper.runAtTickTime(4, () -> {
            try {
                var scan = CookhouseRegionScanner.scanNewCookhouse(level, data, empire, smokerPos, Direction.UP, RegionOrigin.AUTO);
                helper.assertTrue(scan.succeeded(), "cookhouse created: " + scan.failure());
                RegionRecord cookhouse = scan.region();
                data.addRegion(cookhouse);
                helper.assertTrue(CivilianOccupations.assign(level, data, chef, cookhouse).succeeded(), "assigned CHEF");

                // 1) Competent Chef crafts real live vanilla Bread from 3 wheat in chest.
                chef.skills().setLevel(CivilianSkill.CULINARY, 0.50);
                chef.skills().setLevel(CivilianSkill.LOGISTICS, 0.50);
                ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(chestPos);
                chest.setItem(0, new ItemStack(Items.WHEAT, 3));

                ChefWorkScanner scanner = new ChefWorkScanner();
                AiContext ctx = new AiContext(level, chef, data, empire, level.getDayTime(), 0L,
                        ScheduleClock.mmss(10, 0));

                ChefCraftFoodTask craftTask = new ChefCraftFoodTask(scanner);
                helper.assertTrue(craftTask.isEligible(ctx), "craft food task eligible for live bread recipe");
                craftTask.start(ctx);
                for (int t = 0; t < 160; t++) {
                    if (craftTask.tick(ctx) != CivilianAction.Status.RUNNING) {
                        break;
                    }
                }
                craftTask.stop(ctx);
                helper.assertTrue(ChefWorkScanner.countCarriedItems(chef).getOrDefault(Items.BREAD, 0) == 1,
                        "competent chef crafted 1 bread via live vanilla crafting recipe");
                helper.assertTrue(chest.getItem(0).isEmpty(), "wheat consumed from chest");

                // 2) Mastered Chef (CULINARY = 1.0): 20% doubled output across 40 crafts (and zero fumbles).
                chef.inventory().clearContent();
                chef.skills().setLevel(CivilianSkill.CULINARY, 1.0);
                int doubledCount = 0;
                int masterFumbles = 0;
                for (int i = 0; i < 40; i++) {
                    chef.inventory().clearContent();
                    chef.inventory().addItem(new ItemStack(Items.WHEAT, 3));
                    scanner.invalidate();
                    ChefWorkScanner.CraftingPlan plan = scanner.scan(ctx).bestCraftingPlan();
                    helper.assertTrue(plan != null && plan.outputItem() == Items.BREAD, "bread plan ready");
                    ChefCraftFoodAction act = new ChefCraftFoodAction(scanner, plan);
                    act.start(ctx);
                    for (int t = 0; t < 120; t++) {
                        if (act.tick(ctx) != CivilianAction.Status.RUNNING) {
                            break;
                        }
                    }
                    if (act.doubled()) {
                        doubledCount++;
                        helper.assertTrue(act.produced().getCount() == 2, "doubled bread output count is 2");
                    }
                    if (act.fumbled()) {
                        masterFumbles++;
                    }
                }
                helper.assertTrue(masterFumbles == 0, "mastered chef never fumbles");
                helper.assertTrue(doubledCount > 0, "mastered chef (20% double chance) doubled at least 1 of 40 loaves");

                // 3) Unskilled Rookie Chef (CULINARY = 0.0): fumbles occur across 40 crafts (producing charred scrap or aged dish).
                chef.skills().setLevel(CivilianSkill.CULINARY, 0.0);
                int rookieFumbles = 0;
                int charredCount = 0;
                int agedDishCount = 0;
                for (int i = 0; i < 40; i++) {
                    chef.inventory().clearContent();
                    chef.inventory().addItem(new ItemStack(Items.WHEAT, 3));
                    scanner.invalidate();
                    ChefWorkScanner.CraftingPlan plan = scanner.scan(ctx).bestCraftingPlan();
                    ChefCraftFoodAction act = new ChefCraftFoodAction(scanner, plan);
                    act.start(ctx);
                    for (int t = 0; t < 160; t++) {
                        if (act.tick(ctx) != CivilianAction.Status.RUNNING) {
                            break;
                        }
                    }
                    if (act.fumbled()) {
                        rookieFumbles++;
                        if (act.produced().is(EmpireContent.CHARRED_SCRAP.get())) {
                            charredCount++;
                        } else if (FoodSpoilageBridge.get().oldestNonRottingAgeTicks(act.produced()) > 0L) {
                            agedDishCount++;
                        }
                    }
                }
                helper.assertTrue(rookieFumbles > 0, "unskilled rookie chef experienced at least 1 cooking fumble");
                if (!FoodSpoilageBridge.get().isLoaded()) {
                    helper.assertTrue(charredCount == rookieFumbles,
                            "without Simple Spoilage, all rookie fumbles produce charred_scrap");
                } else {
                    helper.assertTrue(charredCount + agedDishCount == rookieFumbles,
                            "with Simple Spoilage, every rookie fumble yields charred_scrap or aged (RIPE/STALE) dish");

                    // 4) Live Simple Spoilage oldest-first extraction & degradeToRipe/degradeToStale check:
                    ItemStack freshBeef = new ItemStack(Items.BEEF, 1);
                    ItemStack ripeBeef = new ItemStack(Items.BEEF, 1);
                    ItemStack staleBeef = new ItemStack(Items.BEEF, 1);
                    FoodSpoilageBridge.get().degradeToRipe(ripeBeef);
                    FoodSpoilageBridge.get().degradeToStale(staleBeef);
                    long ripeAge = FoodSpoilageBridge.get().oldestNonRottingAgeTicks(ripeBeef);
                    long staleAge = FoodSpoilageBridge.get().oldestNonRottingAgeTicks(staleBeef);
                    helper.assertTrue(staleAge > ripeAge && ripeAge > 0L,
                            "staleAge (" + staleAge + ") > ripeAge (" + ripeAge + ") > 0");
                    chest.clearContent();
                    chest.setItem(0, freshBeef);
                    chest.setItem(1, staleBeef);
                    ItemStack extracted = CookhouseContainers.extractOldestNonRottingItem(level, chestPos, Items.BEEF, 1);
                    helper.assertTrue(FoodSpoilageBridge.get().oldestNonRottingAgeTicks(extracted) >= staleAge,
                            "extractOldestNonRottingItem withdrew the older STALE beef ahead of FRESH beef in slot 0");
                    helper.assertTrue(!chest.getItem(0).isEmpty() && chest.getItem(1).isEmpty(),
                            "fresh beef in slot 0 remained untouched while stale beef in slot 1 was taken first");
                }
            } finally {
                chef.discard();
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "chef_indoor_schedule", timeoutTicks = 25)
    public static void chefIsIndoorOccupationWorkingOutsideOutdoorHours(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> placed = new ArrayList<>();
        Player founder = helper.makeMockPlayer(GameType.SURVIVAL);
        EmpireRecord empire = found(helper, founder);
        EmpireSavedData data = EmpireSavedData.of(level);

        BlockPos kitchen = buildRoom(level, mainPos(helper).offset(4, 0, -2), 3, 2, 3, true, placed);
        BlockPos smokerPos = kitchen.offset(0, 0, 0);
        level.setBlock(smokerPos, Blocks.SMOKER.defaultBlockState(), Block.UPDATE_ALL);

        CivilianEntity chef = CivilianSpawning.spawn(level, Vec3.atBottomCenterOf(kitchen.offset(1, 0, 1)), null);
        CivilianRoster.recruit(chef, empire, level);

        helper.runAtTickTime(4, () -> {
            try {
                var scan = CookhouseRegionScanner.scanNewCookhouse(level, data, empire, smokerPos, Direction.UP, RegionOrigin.AUTO);
                helper.assertTrue(scan.succeeded(), "cookhouse created");
                data.addRegion(scan.region());
                helper.assertTrue(CivilianOccupations.assign(level, data, chef, scan.region()).succeeded(), "assigned CHEF");

                helper.assertTrue(chef.workAssignment() != null && chef.workAssignment().indoor(),
                        "CHEF work assignment is marked indoor=true");
                helper.assertTrue(chef.workAssignment().dailyAskTicks() == 8_400,
                        "CHEF daily ask is 7:00 (8,400 ticks)");
                // Verify LocationKey.WORK resolves inside the valid kitchen.
                AiContext ctx = new AiContext(level, chef, data, empire, level.getDayTime(), 0L,
                        ScheduleClock.mmss(2, 30));
                BlockPos workSpot = chef.aiController().locations().resolve(ctx, dev.brights0ng.empire.rules.LocationKey.WORK);
                helper.assertTrue(workSpot != null && scan.region().containsBlock(workSpot),
                        "LocationKey.WORK resolves to a standable spot inside the valid kitchen");
            } finally {
                chef.discard();
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    private ChefJobGameTests() {
    }
}
