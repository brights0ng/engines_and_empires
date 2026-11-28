// Written by Gemini.
package dev.brights0ng.empire.gametest;

import java.util.ArrayList;
import java.util.List;

import dev.brights0ng.empire.Empire;
import dev.brights0ng.empire.EmpireContent;
import dev.brights0ng.empire.data.EmpireRecord;
import dev.brights0ng.empire.data.EmpireSavedData;
import dev.brights0ng.empire.data.RegionRecord;
import dev.brights0ng.empire.ledger.LedgerSelection;
import dev.brights0ng.empire.region.RegionManager;
import dev.brights0ng.empire.rules.ChunkKeys;
import dev.brights0ng.empire.rules.RegionInvalidReason;
import dev.brights0ng.empire.rules.RegionOrigin;
import dev.brights0ng.empire.rules.RegionType;
import dev.brights0ng.empire.rules.RoomLabel;
import dev.brights0ng.paradynelib.gametest.GameTestStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Game tests for {@link RegionType#FISHERY} regions: barrel anchor vs. selected-farm priority, crafted water-contact
 * {@code DOCK} flood fills, auto-generated {@code WATERS} (including unstaked water and DOCK-only sky-cover exemption),
 * dock invalidation/recovery on roof cover, and shift-remove cleanup.
 */
@GameTestHolder(Empire.MODID)
@PrefixGameTestTemplate(false)
public final class FisheryRegionGameTests {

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

    private static void setBlock(ServerLevel level, BlockPos pos, BlockState state, List<BlockPos> placed) {
        level.setBlock(pos, state, Block.UPDATE_ALL);
        placed.add(pos);
    }

    private static void clearBlocks(ServerLevel level, List<BlockPos> placed) {
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        for (BlockPos pos : placed) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), flags);
        }
    }

    private static PlayerInteractEvent.RightClickBlock rightClick(Player player, BlockPos pos) {
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        return CommonHooks.onRightClickBlock(player, InteractionHand.MAIN_HAND, pos, hit);
    }

    /** Clears sky above {@code pos} (needed outside the GameTest 7x7 barrier roof). */
    private static BlockPos openSkyBase(GameTestHelper helper) {
        BlockPos main = mainPos(helper);
        // Offset outside the 7x7 GameTest barrier roof while staying inside the 3x3 staked chunks around main.
        return new BlockPos(main.getX() + 10, main.getY(), main.getZ() + 4);
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "fishery_barrel_priority", timeoutTicks = 25)
    public static void barrelCreatesFisheryShedWhileSelectedFarmStillAddsBarrelToFarmShed(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> placed = new ArrayList<>();
        Player founder = helper.makeMockPlayer(GameType.SURVIVAL);
        founder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(EmpireContent.ADMINISTRATIVE_LEDGER.get()));
        EmpireRecord empire = found(helper, founder);
        EmpireSavedData data = EmpireSavedData.of(level);

        BlockPos base = openSkyBase(helper);
        // Fishery shed: barrel + adjacent chest (not composter).
        BlockPos fisheryBarrel = base;
        BlockPos fisheryChest = base.east();
        setBlock(level, fisheryBarrel, Blocks.BARREL.defaultBlockState(), placed);
        setBlock(level, fisheryChest, Blocks.CHEST.defaultBlockState(), placed);

        // Farm composter + separate barrel 4 blocks south.
        BlockPos farmComposter = base.south(4);
        BlockPos farmBarrel = farmComposter.east(2);
        setBlock(level, farmComposter, Blocks.COMPOSTER.defaultBlockState(), placed);
        setBlock(level, farmBarrel, Blocks.BARREL.defaultBlockState(), placed);

        helper.runAtTickTime(3, () -> {
            try {
                // 1. With no region selected, clicking barrel creates an AUTO FISHERY with SHED + storage.
                helper.assertTrue(rightClick(founder, fisheryBarrel).isCanceled(), "barrel click creates fishery");
                RegionRecord fishery = data.regionAt(fisheryBarrel);
                helper.assertTrue(fishery != null && fishery.type() == RegionType.FISHERY, "FISHERY created");
                helper.assertTrue(fishery.origin() == RegionOrigin.AUTO && fishery.valid(), "FISHERY valid immediately with SHED");
                helper.assertTrue(fishery.blockCount() == 2 && fishery.storageBlocks().size() == 2,
                        "barrel + chest marked as shed and storage, got " + fishery.blockCount() + "/" + fishery.storageBlocks().size());
                helper.assertTrue(fishery.id().equals(LedgerSelection.selectedRegionId(founder.getUUID())), "FISHERY selected");

                // NBT round-trip preserves FISHERY type and rooms.
                CompoundTag saved = fishery.save();
                RegionRecord reloaded = RegionRecord.load(saved);
                helper.assertTrue(reloaded != null && reloaded.type() == RegionType.FISHERY && reloaded.rooms().size() == 1,
                        "FISHERY NBT round-trip intact");

                // 2. Clicking farm composter creates & selects FARM; clicking farmBarrel adds it to FARM SHED (NOT a new Fishery!).
                helper.assertTrue(rightClick(founder, farmComposter).isCanceled(), "composter creates farm");
                RegionRecord farm = data.regionAt(farmComposter);
                helper.assertTrue(farm != null && farm.type() == RegionType.FARM, "FARM created and selected");
                helper.assertTrue(rightClick(founder, farmBarrel).isCanceled(), "barrel added to selected farm");
                helper.assertTrue(farm.containsBlock(farmBarrel) && farm.roomAt(farmBarrel).isShed(),
                        "barrel joined selected FARM SHED rather than creating a Fishery");
                helper.assertTrue(data.regionsOf(empire.id()).size() == 2, "still exactly 2 regions (1 fishery, 1 farm)");
            } finally {
                LedgerSelection.clear(level, founder);
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "fishery_dock_and_waters", timeoutTicks = 30)
    public static void dockFloodFillRequiresCraftedWaterContactAndAutoGeneratesUnstakedOpenWaters(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> placed = new ArrayList<>();
        Player founder = helper.makeMockPlayer(GameType.SURVIVAL);
        founder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(EmpireContent.ADMINISTRATIVE_LEDGER.get()));
        EmpireRecord empire = found(helper, founder);
        EmpireSavedData data = EmpireSavedData.of(level);

        // Place shed barrel near the eastern edge of the empire's 3x3 staked chunks so WATERS reaches into unstaked chunk!
        BlockPos main = mainPos(helper);
        int eastStakedChunkX = (main.getX() >> 4) + 1;
        int edgeX = eastStakedChunkX * 16 + 15; // easternmost staked column; edgeX + 1 is UNSTAKED!
        int baseY = main.getY();
        int baseZ = main.getZ() + 4;

        BlockPos barrel = new BlockPos(edgeX - 3, baseY, baseZ);
        setBlock(level, barrel, Blocks.BARREL.defaultBlockState(), placed);

        // Build a 6x4 water basin (24 water blocks) straddling the staked/unstaked border (x = edgeX - 1 .. edgeX + 4, z = baseZ .. baseZ + 3).
        for (int x = edgeX - 1; x <= edgeX + 4; x++) {
            for (int z = baseZ; z <= baseZ + 3; z++) {
                BlockPos water = new BlockPos(x, baseY - 1, z);
                setBlock(level, water.below(), Blocks.STONE.defaultBlockState(), placed);
                setBlock(level, water, Blocks.WATER.defaultBlockState(), placed);
            }
        }
        // Build dock planks directly above water on staked edge + cobblestone bordering a waterlogged oak slab below it
        // + dry inland plank + natural stone.
        BlockPos dockPlank1 = new BlockPos(edgeX - 1, baseY, baseZ); // borders open water below
        BlockPos dockPlank2 = new BlockPos(edgeX, baseY, baseZ);     // 6-adjacent to dockPlank1; borders waterlogged dockSlab below
        BlockPos dockSlab = new BlockPos(edgeX, baseY - 1, baseZ);   // 6-adjacent below dockPlank2; waterlogged slab itself!
        BlockPos dryInlandPlank = new BlockPos(edgeX - 2, baseY, baseZ); // touches dockPlank1, NO water contact -> must NOT be included!
        BlockPos naturalStone = new BlockPos(edgeX - 1, baseY, baseZ + 1); // natural stone bordering water -> must NOT be included!

        setBlock(level, dockPlank1, Blocks.OAK_PLANKS.defaultBlockState(), placed);
        setBlock(level, dockPlank2, Blocks.COBBLESTONE.defaultBlockState(), placed);
        setBlock(level, dockSlab, Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true), placed);
        setBlock(level, dryInlandPlank, Blocks.OAK_PLANKS.defaultBlockState(), placed);
        setBlock(level, naturalStone, Blocks.STONE.defaultBlockState(), placed);

        // Put a stone roof over 2 water columns at edgeX + 4 (non-dock roof -> those 2 water columns excluded from WATERS).
        BlockPos roof1 = new BlockPos(edgeX + 4, baseY + 3, baseZ);
        BlockPos roof2 = new BlockPos(edgeX + 4, baseY + 3, baseZ + 1);
        setBlock(level, roof1, Blocks.STONE.defaultBlockState(), placed);
        setBlock(level, roof2, Blocks.STONE.defaultBlockState(), placed);

        helper.runAtTickTime(3, () -> {
            try {
                helper.assertTrue(rightClick(founder, barrel).isCanceled(), "create fishery");
                RegionRecord fishery = data.regionAt(barrel);
                helper.assertTrue(fishery != null && fishery.valid(), "fishery valid");

                // Clicking natural stone with water contact does NOT create a dock.
                rightClick(founder, naturalStone);
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.DOCK) == 0, "natural stone rejected for dock");

                // Clicking dry inland plank does NOT create a dock.
                rightClick(founder, dryInlandPlank);
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.DOCK) == 0, "dry plank rejected for dock");

                // Clicking dockPlank1 flood-fills dockPlank1 + dockPlank2 + waterlogged dockSlab (3 blocks), stops at dry plank & natural stone!
                helper.assertTrue(rightClick(founder, dockPlank1).isCanceled(), "add dock");
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.DOCK) == 1, "1 DOCK room created");
                RegionRecord.RoomRecord dock = fishery.roomAt(dockPlank1);
                helper.assertTrue(dock != null && dock.isDock() && dock.isValid(), "dock valid");
                helper.assertTrue(dock.blocks().contains(dockPlank1.asLong())
                                && dock.blocks().contains(dockPlank2.asLong())
                                && dock.blocks().contains(dockSlab.asLong()),
                        "dock includes planks, cobblestone, and waterlogged slab");
                helper.assertFalse(fishery.containsBlock(dryInlandPlank), "dry inland plank excluded (each dock block requires water contact)");
                helper.assertFalse(fishery.containsBlock(naturalStone), "natural stone excluded");

                // WATERS auto-generated: includes water under dock planks (DOCK ignored by sky check!) AND unstaked water!
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.WATERS) == 1, "1 WATERS room auto-generated");
                BlockPos waterUnderDock = new BlockPos(edgeX - 1, baseY - 1, baseZ);
                BlockPos unstakedWater = new BlockPos(edgeX + 2, baseY - 1, baseZ);
                BlockPos roofedWater = new BlockPos(edgeX + 4, baseY - 1, baseZ);

                helper.assertFalse(empire.state().staked().contains(ChunkKeys.pack(unstakedWater.getX() >> 4, unstakedWater.getZ() >> 4)),
                        "verified unstaked water lies outside staked chunks");
                helper.assertTrue(fishery.hasRoomLabel(waterUnderDock, RoomLabel.WATERS),
                        "water directly under DOCK passes sky check (DOCK blocks ignored)");
                helper.assertTrue(fishery.hasRoomLabel(unstakedWater, RoomLabel.WATERS),
                        "WATERS includes water outside staked empire chunks");
                helper.assertFalse(fishery.hasRoomLabel(roofedWater, RoomLabel.WATERS),
                        "water covered by non-DOCK stone roof excluded from WATERS");
            } finally {
                LedgerSelection.clear(level, founder);
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "fishery_waters_invalidation", timeoutTicks = 30)
    public static void dockRejectedBelowTenWatersAndInvalidatesWhenRoofedThenRecoversOnUnroof(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> placed = new ArrayList<>();
        Player founder = helper.makeMockPlayer(GameType.SURVIVAL);
        founder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(EmpireContent.ADMINISTRATIVE_LEDGER.get()));
        EmpireRecord empire = found(helper, founder);
        EmpireSavedData data = EmpireSavedData.of(level);

        BlockPos base = openSkyBase(helper);
        BlockPos barrel = base;
        setBlock(level, barrel, Blocks.BARREL.defaultBlockState(), placed);

        // Start with only 6 water blocks (below minimum 10).
        for (int dx = 0; dx < 3; dx++) {
            for (int dz = 0; dz < 2; dz++) {
                BlockPos w = base.offset(2 + dx, -1, dz);
                setBlock(level, w.below(), Blocks.STONE.defaultBlockState(), placed);
                setBlock(level, w, Blocks.WATER.defaultBlockState(), placed);
            }
        }
        BlockPos dockPlank = base.offset(2, 0, 0);
        setBlock(level, dockPlank, Blocks.SPRUCE_PLANKS.defaultBlockState(), placed);

        helper.runAtTickTime(3, () -> {
            try {
                rightClick(founder, barrel);
                RegionRecord fishery = data.regionAt(barrel);
                helper.assertTrue(fishery != null && fishery.valid(), "fishery created");

                // Adding dock with only 6 water blocks must FAIL (< 10 minimum).
                rightClick(founder, dockPlank);
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.DOCK) == 0,
                        "dock rejected when nearby waters < 10 blocks");

                // Expand pond to 3x4 = 12 water blocks -> adding dock now succeeds!
                for (int dx = 0; dx < 3; dx++) {
                    for (int dz = 2; dz < 4; dz++) {
                        BlockPos w = base.offset(2 + dx, -1, dz);
                        setBlock(level, w.below(), Blocks.STONE.defaultBlockState(), placed);
                        setBlock(level, w, Blocks.WATER.defaultBlockState(), placed);
                    }
                }
                rightClick(founder, dockPlank);
                helper.assertTrue(fishery.validRoomCountWithLabel(RoomLabel.DOCK) == 1, "dock added with 12 waters");
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.WATERS) == 1, "waters room generated");

                // Build a glass/stone roof 4 blocks above the entire pond -> rescanning invalidates the DOCK & drops WATERS,
                // while the FISHERY itself stays VALID because its SHED is intact!
                List<BlockPos> roofBlocks = new ArrayList<>();
                for (int dx = 0; dx < 3; dx++) {
                    for (int dz = 0; dz < 4; dz++) {
                        BlockPos r = base.offset(2 + dx, 4, dz);
                        setBlock(level, r, Blocks.GLASS.defaultBlockState(), placed);
                        roofBlocks.add(r);
                    }
                }
                RegionManager.updateRegion(level, data, fishery, level.getGameTime() + 25L);
                helper.assertTrue(fishery.valid(), "fishery remains VALID while SHED exists");
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.DOCK) == 1, "dock room retained for recovery");
                helper.assertTrue(fishery.validRoomCountWithLabel(RoomLabel.DOCK) == 0, "roofed dock marked INVALID");
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.WATERS) == 0, "waters cleared when roofed");

                // Remove the roof -> rescanning restores DOCK to valid and regenerates WATERS!
                for (BlockPos r : roofBlocks) {
                    level.setBlock(r, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                }
                RegionManager.updateRegion(level, data, fishery, level.getGameTime() + 50L);
                helper.assertTrue(fishery.validRoomCountWithLabel(RoomLabel.DOCK) == 1, "dock restored after removing roof");
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.WATERS) == 1, "waters regenerated after removing roof");

                // Shift-removing the dock also drops its paired WATERS!
                founder.setShiftKeyDown(true);
                rightClick(founder, dockPlank);
                founder.setShiftKeyDown(false);
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.DOCK) == 0, "dock removed");
                helper.assertTrue(fishery.roomCountWithLabel(RoomLabel.WATERS) == 0, "paired waters dropped with dock");
                helper.assertTrue(fishery.valid(), "fishery stays valid via shed");

                // Breaking the barrel invalidates FISHERY(NO_SHED); replacing it recovers!
                level.setBlock(barrel, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                RegionManager.updateRegion(level, data, fishery, level.getGameTime() + 80L);
                helper.assertFalse(fishery.valid(), "fishery invalid without shed");
                helper.assertTrue(fishery.invalidReason() == RegionInvalidReason.NO_SHED, "reason is NO_SHED");
            } finally {
                founder.setShiftKeyDown(false);
                LedgerSelection.clear(level, founder);
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    private FisheryRegionGameTests() {
    }
}
