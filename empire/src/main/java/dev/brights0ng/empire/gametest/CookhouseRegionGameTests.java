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
import dev.brights0ng.empire.data.EmpireRecord;
import dev.brights0ng.empire.data.EmpireSavedData;
import dev.brights0ng.empire.data.RegionRecord;
import dev.brights0ng.empire.ledger.LedgerSelection;
import dev.brights0ng.empire.region.CookhouseRegionScanner;
import dev.brights0ng.empire.region.RegionManager;
import dev.brights0ng.empire.rules.ChunkKeys;
import dev.brights0ng.empire.rules.Occupation;
import dev.brights0ng.empire.rules.RegionInvalidReason;
import dev.brights0ng.empire.rules.RegionType;
import dev.brights0ng.empire.rules.RoomLabel;
import dev.brights0ng.paradynelib.gametest.GameTestStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Game tests for {@link RegionType#COOKHOUSE} creation, single-room + separator-connected room expansion (doors,
 * trapdoors, fence gates), {@code KITCHEN}/{@code CELLAR}/{@code INDOOR}/{@code OUTDOOR} classification, mixed
 * kitchen+cellar &amp; outdoor-cellar &amp; dark-room invalidation, and shift-removal / Chef pausing.
 */
@GameTestHolder(Empire.MODID)
@PrefixGameTestTemplate(false)
public final class CookhouseRegionGameTests {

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
            BlockPos torch = origin.offset(innerW / 2, 0, innerD / 2);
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

    private static PlayerInteractEvent.RightClickBlock rightClick(Player player, BlockPos pos, Direction face) {
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), face, pos, false);
        return CommonHooks.onRightClickBlock(player, InteractionHand.MAIN_HAND, pos, hit);
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "cookhouse_rooms_separators", timeoutTicks = 30)
    public static void cookhouseCreatedBySmokerSingleRoomOnlyAndConnectedRoomsAddedBeyondSeparators(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> placed = new ArrayList<>();
        Player founder = helper.makeMockPlayer(GameType.SURVIVAL);
        founder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(EmpireContent.ADMINISTRATIVE_LEDGER.get()));
        EmpireRecord empire = found(helper, founder);
        EmpireSavedData data = EmpireSavedData.of(level);

        // Kitchen room (small 3x2x3 — no volume minimum!), smoker + chest + torch.
        BlockPos kitchen = buildRoom(level, mainPos(helper).offset(4, 2, -2), 3, 2, 3, true, placed);
        BlockPos smokerPos = kitchen.offset(0, 0, 0);
        BlockPos chestPos = kitchen.offset(2, 0, 0);
        level.setBlock(smokerPos, Blocks.SMOKER.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
        placed.add(smokerPos);
        placed.add(chestPos);

        // Pantry room east of kitchen (3x1x3 — height 1, verifying no height minimum!) connected via fence gate.
        BlockPos pantry = buildRoom(level, kitchen.offset(4, 0, 0), 3, 1, 3, true, placed);
        BlockPos gatePos = kitchen.offset(3, 0, 1);
        level.setBlock(gatePos, Blocks.OAK_FENCE_GATE.defaultBlockState(), Block.UPDATE_ALL);
        placed.add(gatePos);

        // Lower room directly beneath kitchen connected via trapdoor in the kitchen floor (at y - 1).
        BlockPos cellar = buildRoom(level, kitchen.offset(0, -3, 0), 3, 2, 3, true, placed);
        BlockPos trapdoorPos = kitchen.offset(1, -1, 1);
        level.setBlock(trapdoorPos, Blocks.OAK_TRAPDOOR.defaultBlockState(), Block.UPDATE_ALL);
        placed.add(trapdoorPos);

        // Disconnected room with a vanilla furnace (must NOT create a cookhouse and must fail NOT_CONNECTED).
        BlockPos detached = buildRoom(level, kitchen.offset(0, 0, 6), 3, 2, 3, true, placed);
        BlockPos detachedFurnace = detached.offset(0, 0, 0);
        level.setBlock(detachedFurnace, Blocks.FURNACE.defaultBlockState(), Block.UPDATE_ALL);
        placed.add(detachedFurnace);

        // If Simple Spoilage ice_chest is loaded (coreless run), place one in cellar to test CELLAR labeling live!
        Optional<Block> iceChestOpt = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("simple_spoilage:ice_chest"));
        BlockPos iceChestPos = cellar.offset(0, 0, 0);
        if (iceChestOpt.isPresent()) {
            level.setBlock(iceChestPos, iceChestOpt.get().defaultBlockState(), Block.UPDATE_ALL);
            placed.add(iceChestPos);
        }

        helper.runAtTickTime(4, () -> {
            try {
                // 1) Vanilla furnace alone does NOT create a COOKHOUSE.
                PlayerInteractEvent.RightClickBlock furnaceClick = rightClick(founder, detachedFurnace, Direction.UP);
                helper.assertFalse(furnaceClick.isCanceled(), "clicking unclaimed vanilla furnace does not create COOKHOUSE");
                helper.assertTrue(data.regionAt(detachedFurnace) == null, "no region created at vanilla furnace");

                // 2) Smoker creates a single-room AUTO COOKHOUSE (KITCHEN, INDOOR) and selects it.
                helper.assertTrue(rightClick(founder, smokerPos, Direction.UP).isCanceled(), "smoker click creates COOKHOUSE");
                RegionRecord cookhouse = data.regionAt(smokerPos);
                helper.assertTrue(cookhouse != null && cookhouse.valid() && cookhouse.type() == RegionType.COOKHOUSE,
                        "valid COOKHOUSE created at smoker");
                helper.assertTrue(cookhouse.rooms().size() == 1, "only seed kitchen room generated initially");
                helper.assertTrue(cookhouse.roomAt(smokerPos).isKitchen() && cookhouse.roomAt(smokerPos).isIndoor(),
                        "seed room labelled KITCHEN + INDOOR");
                helper.assertTrue(cookhouse.isStorageBlock(chestPos), "chest in kitchen tracked as storage");
                helper.assertTrue(cookhouse.id().equals(LedgerSelection.selectedRegionId(founder.getUUID())),
                        "COOKHOUSE selected");

                // 3) Clicking pantry floor beyond fence gate adds the 1-block-tall simple INDOOR room!
                helper.assertTrue(rightClick(founder, pantry.offset(1, -1, 1), Direction.UP).isCanceled(),
                        "clicking pantry floor beyond fence gate handled");
                helper.assertTrue(cookhouse.rooms().size() == 2 && cookhouse.containsBlock(pantry.offset(1, 0, 1)),
                        "1-block-tall pantry added beyond fence gate");
                helper.assertTrue(cookhouse.isSeparator(gatePos), "fence gate recorded as separator");
                RegionRecord.RoomRecord pantryRoom = cookhouse.roomAt(pantry.offset(1, 0, 1));
                helper.assertTrue(pantryRoom != null && pantryRoom.isIndoor() && !pantryRoom.isKitchen() && !pantryRoom.isCellar(),
                        "pantry is simple INDOOR room");

                // 4) Clicking cellar floor beneath trapdoor adds the lower room!
                helper.assertTrue(rightClick(founder, cellar.offset(2, -1, 2), Direction.UP).isCanceled(),
                        "clicking cellar floor beyond trapdoor handled");
                helper.assertTrue(cookhouse.rooms().size() == 3 && cookhouse.containsBlock(cellar.offset(2, 0, 2)),
                        "lower room added beyond trapdoor");
                helper.assertTrue(cookhouse.isSeparator(trapdoorPos), "trapdoor recorded as separator");
                RegionRecord.RoomRecord cellarRoom = cookhouse.roomAt(cellar.offset(2, 0, 2));
                if (iceChestOpt.isPresent()) {
                    helper.assertTrue(cellarRoom != null && cellarRoom.isCellar() && cellarRoom.isIndoor() && cellarRoom.isValid(),
                            "room with ice_chest labelled valid indoor CELLAR");
                    helper.assertTrue(cookhouse.isStorageBlock(iceChestPos), "ice_chest tracked in storageBlocks");
                }

                // 5) Clicking disconnected room fails NOT_CONNECTED and does NOT add it.
                CookhouseRegionScanner.AddRoomResult notConn = CookhouseRegionScanner.addRoom(
                        level, data, empire, cookhouse, detached.offset(1, -1, 1), Direction.UP);
                helper.assertFalse(notConn.succeeded(), "disconnected room rejected");
                helper.assertTrue(notConn.failure() == RegionInvalidReason.NOT_CONNECTED,
                        "failure is NOT_CONNECTED, got " + notConn.failure());

                // 6) Placing a vanilla furnace inside pantry turns pantry into a valid KITCHEN on rescan!
                level.setBlock(pantry.offset(2, 0, 2), Blocks.FURNACE.defaultBlockState(), Block.UPDATE_ALL);
                RegionManager.updateRegion(level, data, cookhouse, level.getGameTime() + 25L);
                RegionRecord.RoomRecord upgraded = cookhouse.roomAt(pantry.offset(1, 0, 1));
                helper.assertTrue(upgraded != null && upgraded.isKitchen() && upgraded.isValid(),
                        "placing vanilla furnace upgrades simple room to valid KITCHEN");
            } finally {
                LedgerSelection.clear(level, founder);
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "cookhouse_validation", timeoutTicks = 30)
    public static void cookhouseOutdoorKitchenValidWhileDarkRoomMixedAndOutdoorCellarInvalidate(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> placed = new ArrayList<>();
        Player founder = helper.makeMockPlayer(GameType.SURVIVAL);
        founder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(EmpireContent.ADMINISTRATIVE_LEDGER.get()));
        EmpireRecord empire = found(helper, founder);
        EmpireSavedData data = EmpireSavedData.of(level);

        // Place outside the 7x7 GameTest barrier roof (x offset >= 6) so sky exposure checks are real!
        BlockPos base = mainPos(helper).offset(6, 0, -2);

        // 1) Roofed open-sided outdoor kitchen (3x2x3 floor + roof, open walls, lit with torch) + smoker.
        for (int dx = 0; dx < 3; dx++) {
            for (int dz = 0; dz < 3; dz++) {
                BlockPos floor = base.offset(dx, -1, dz);
                BlockPos roof = base.offset(dx, 2, dz);
                level.setBlock(floor, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
                level.setBlock(roof, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
                placed.add(floor);
                placed.add(roof);
                for (int dy = 0; dy < 2; dy++) {
                    BlockPos air = base.offset(dx, dy, dz);
                    level.setBlock(air, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                    placed.add(air);
                }
            }
        }
        BlockPos outdoorSmoker = base.offset(0, 0, 0);
        BlockPos outdoorTorch = base.offset(1, 0, 1);
        level.setBlock(outdoorSmoker, Blocks.SMOKER.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(outdoorTorch, Blocks.TORCH.defaultBlockState(), Block.UPDATE_ALL);

        // 2) Completely unroofed smoker (no roof at all) at base + (5, 0, 0) -> must fail EXPOSED_TO_SKY.
        BlockPos skyFloor = base.offset(5, -1, 0);
        BlockPos skySmoker = base.offset(5, 0, 0);
        level.setBlock(skyFloor, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(skySmoker, Blocks.SMOKER.defaultBlockState(), Block.UPDATE_ALL);
        placed.add(skyFloor);
        placed.add(skySmoker);

        // 3) Dark enclosed kitchen at base + (0, 0, 6) -> must fail TOO_DARK.
        BlockPos darkRoom = buildRoom(level, base.offset(0, 0, 6), 3, 2, 3, false, placed);
        BlockPos darkSmoker = darkRoom.offset(0, 0, 0);
        level.setBlock(darkSmoker, Blocks.SMOKER.defaultBlockState(), Block.UPDATE_ALL);

        // 4) Farm & Charm stove (requiredRuntime!) creates a valid COOKHOUSE too!
        Optional<Block> fcStove = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("farm_and_charm:stove"));
        BlockPos fcRoom = buildRoom(level, base.offset(6, 0, 6), 3, 2, 3, true, placed);
        BlockPos fcStovePos = fcRoom.offset(0, 0, 0);
        if (fcStove.isPresent()) {
            level.setBlock(fcStovePos, fcStove.get().defaultBlockState(), Block.UPDATE_ALL);
        }

        // Optional: Simple Spoilage ice_chest for mixed kitchen+cellar and outdoor cellar invalidation checks.
        Optional<Block> iceChestOpt = BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse("simple_spoilage:ice_chest"));

        helper.runAtTickTime(5, () -> {
            try {
                // Roofed open-sided outdoor kitchen succeeds!
                CookhouseRegionScanner.ScanResult outdoorScan = CookhouseRegionScanner.scanNewCookhouse(
                        level, data, empire, outdoorSmoker, Direction.UP, dev.brights0ng.empire.rules.RegionOrigin.AUTO);
                helper.assertTrue(outdoorScan.succeeded(),
                        "roofed open-sided lit outdoor kitchen is VALID: " + outdoorScan.failure());
                RegionRecord outdoorKitchen = outdoorScan.region();
                helper.assertTrue(outdoorKitchen.roomAt(outdoorSmoker).isKitchen()
                                && outdoorKitchen.roomAt(outdoorSmoker).isOutdoor(),
                        "outdoor kitchen labelled KITCHEN + OUTDOOR");

                // Unroofed smoker fails EXPOSED_TO_SKY.
                CookhouseRegionScanner.ScanResult skyScan = CookhouseRegionScanner.scanNewCookhouse(
                        level, data, empire, skySmoker, Direction.UP, dev.brights0ng.empire.rules.RegionOrigin.AUTO);
                helper.assertFalse(skyScan.succeeded(), "unroofed smoker rejected");
                helper.assertTrue(skyScan.failure() == RegionInvalidReason.EXPOSED_TO_SKY,
                        "unroofed smoker reason is EXPOSED_TO_SKY, got " + skyScan.failure());

                // Dark kitchen fails TOO_DARK.
                CookhouseRegionScanner.ScanResult darkScan = CookhouseRegionScanner.scanNewCookhouse(
                        level, data, empire, darkSmoker, Direction.UP, dev.brights0ng.empire.rules.RegionOrigin.AUTO);
                helper.assertFalse(darkScan.succeeded(), "dark kitchen rejected");
                helper.assertTrue(darkScan.failure() == RegionInvalidReason.TOO_DARK,
                        "dark kitchen reason is TOO_DARK, got " + darkScan.failure());

                // Farm & Charm stove creates a valid COOKHOUSE!
                if (fcStove.isPresent()) {
                    CookhouseRegionScanner.ScanResult fcScan = CookhouseRegionScanner.scanNewCookhouse(
                            level, data, empire, fcStovePos, Direction.UP, dev.brights0ng.empire.rules.RegionOrigin.AUTO);
                    helper.assertTrue(fcScan.succeeded(), "Farm & Charm stove creates valid COOKHOUSE: " + fcScan.failure());
                }

                // Mixed KITCHEN + CELLAR & outdoor CELLAR checks when simple_spoilage:ice_chest is present.
                if (iceChestOpt.isPresent()) {
                    data.addRegion(outdoorKitchen);
                    // Put an ice_chest into the outdoor kitchen -> MIXED_KITCHEN_CELLAR invalidates the cookhouse!
                    BlockPos icePos = base.offset(2, 0, 2);
                    level.setBlock(icePos, iceChestOpt.get().defaultBlockState(), Block.UPDATE_ALL);
                    RegionManager.updateRegion(level, data, outdoorKitchen, level.getGameTime() + 25L);
                    helper.assertFalse(outdoorKitchen.valid(), "room with both smoker and ice_chest invalidates");
                    helper.assertTrue(outdoorKitchen.invalidReason() == RegionInvalidReason.MIXED_KITCHEN_CELLAR,
                            "reason is MIXED_KITCHEN_CELLAR, got " + outdoorKitchen.invalidReason());

                    // Remove ice_chest -> recovers to VALID; build an outdoor cellar across a door -> CELLAR_OUTDOOR!
                    level.setBlock(icePos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                    RegionManager.updateRegion(level, data, outdoorKitchen, level.getGameTime() + 50L);
                    helper.assertTrue(outdoorKitchen.valid(), "removing ice_chest restores valid kitchen");

                    // Add an outdoor cellar room connected via door on west side (x = -2..-4) with ice_chest -> rejected!
                    BlockPos doorLow = base.offset(-1, 0, 1);
                    BlockPos doorHigh = base.offset(-1, 1, 1);
                    int dFlags = Block.UPDATE_ALL | Block.UPDATE_KNOWN_SHAPE;
                    level.setBlock(doorLow, Blocks.OAK_DOOR.defaultBlockState(), dFlags);
                    level.setBlock(doorHigh, Blocks.OAK_DOOR.defaultBlockState()
                            .setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), dFlags);
                    placed.add(doorLow);
                    placed.add(doorHigh);
                    for (int dx = -3; dx <= -2; dx++) {
                        for (int dz = 0; dz < 3; dz++) {
                            BlockPos fl = base.offset(dx, -1, dz);
                            BlockPos rf = base.offset(dx, 2, dz);
                            level.setBlock(fl, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
                            level.setBlock(rf, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
                            placed.add(fl);
                            placed.add(rf);
                            for (int dy = 0; dy < 2; dy++) {
                                BlockPos air = base.offset(dx, dy, dz);
                                level.setBlock(air, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                                placed.add(air);
                            }
                        }
                    }
                    level.setBlock(base.offset(-2, 0, 0), Blocks.TORCH.defaultBlockState(), Block.UPDATE_ALL);
                    level.setBlock(base.offset(-2, 0, 2), iceChestOpt.get().defaultBlockState(), Block.UPDATE_ALL);
                    CookhouseRegionScanner.AddRoomResult outCellar = CookhouseRegionScanner.addRoom(
                            level, data, empire, outdoorKitchen, base.offset(-2, -1, 1), Direction.UP);
                    helper.assertFalse(outCellar.succeeded(), "outdoor cellar rejected");
                    helper.assertTrue(outCellar.failure() == RegionInvalidReason.CELLAR_OUTDOOR,
                            "outdoor cellar reason is CELLAR_OUTDOOR, got " + outCellar.failure());
                }
            } finally {
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "cookhouse_lifecycle", timeoutTicks = 50)
    public static void cookhouseInvalidationPausesChefAndShiftDeleteUnassignsChef(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> placed = new ArrayList<>();
        Player founder = helper.makeMockPlayer(GameType.SURVIVAL);
        founder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(EmpireContent.ADMINISTRATIVE_LEDGER.get()));
        EmpireRecord empire = found(helper, founder);
        EmpireSavedData data = EmpireSavedData.of(level);

        BlockPos kitchen = buildRoom(level, mainPos(helper).offset(4, 0, -2), 3, 2, 3, true, placed);
        BlockPos smokerPos = kitchen.offset(0, 0, 0);
        BlockPos torchPos = kitchen.offset(1, 0, 1);
        level.setBlock(smokerPos, Blocks.SMOKER.defaultBlockState(), Block.UPDATE_ALL);

        CivilianEntity chef = CivilianSpawning.spawn(level, Vec3.atBottomCenterOf(kitchen.offset(2, 0, 2)), null);
        CivilianRoster.recruit(chef, empire, level);
        RegionRecord[] cookhouseRef = new RegionRecord[1];
        Runnable cleanup = () -> {
            founder.setShiftKeyDown(false);
            LedgerSelection.clear(level, founder);
            chef.discard();
            disband(helper, empire);
            clearBlocks(level, placed);
        };

        helper.runAtTickTime(4, () -> {
            try {
                helper.assertTrue(rightClick(founder, smokerPos, Direction.UP).isCanceled(), "create cookhouse");
                RegionRecord cookhouse = data.regionAt(smokerPos);
                helper.assertTrue(cookhouse != null && cookhouse.valid(), "cookhouse valid");
                cookhouseRef[0] = cookhouse;

                // Assign citizen as CHEF (capacity 1).
                var assign = CivilianOccupations.assign(level, data, chef, cookhouse);
                helper.assertTrue(assign.succeeded() && assign.occupation() == Occupation.CHEF,
                        "assigned citizen as CHEF");
                helper.assertTrue(CivilianOccupations.occupationOf(chef) == Occupation.CHEF, "occupation is CHEF");

                // Break torch -> let chunk light updates settle so kitchen becomes TOO_DARK.
                level.setBlock(torchPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            } catch (Throwable t) {
                cleanup.run();
                throw t;
            }
        });

        helper.runAtTickTime(10, () -> {
            try {
                RegionRecord cookhouse = cookhouseRef[0];
                RegionManager.updateRegion(level, data, cookhouse, level.getGameTime() + 25L);
                helper.assertFalse(cookhouse.valid(), "unlit cookhouse invalidated");
                helper.assertTrue(cookhouse.invalidReason() == RegionInvalidReason.TOO_DARK,
                        "reason is TOO_DARK, got " + cookhouse.invalidReason());
                helper.assertTrue(CivilianOccupations.occupationOf(chef) == Occupation.CHEF,
                        "invalidation pauses chef without unassigning");

                // Re-light -> let light settle before recovery check.
                level.setBlock(torchPos, Blocks.TORCH.defaultBlockState(), Block.UPDATE_ALL);
            } catch (Throwable t) {
                cleanup.run();
                throw t;
            }
        });

        helper.runAtTickTime(16, () -> {
            try {
                RegionRecord cookhouse = cookhouseRef[0];
                RegionManager.updateRegion(level, data, cookhouse, level.getGameTime() + 50L);
                helper.assertTrue(cookhouse.valid(), "re-lighting restores cookhouse");

                // Shift-right-click last room deletes cookhouse and detaches chef to UNEMPLOYED.
                founder.setShiftKeyDown(true);
                helper.assertTrue(rightClick(founder, smokerPos, Direction.UP).isCanceled(), "shift-click deletes cookhouse");
                helper.assertTrue(data.region(cookhouse.id()) == null, "cookhouse deleted");
                helper.assertTrue(CivilianOccupations.occupationOf(chef) == Occupation.UNEMPLOYED,
                        "deleting cookhouse returns chef to UNEMPLOYED");
            } finally {
                cleanup.run();
            }
            helper.succeed();
        });
    }

    private CookhouseRegionGameTests() {
    }
}
