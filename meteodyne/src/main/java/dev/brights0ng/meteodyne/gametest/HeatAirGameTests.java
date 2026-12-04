// Edited by Claude: the region tests ported to AIRFLOW or dropped with LEGACY (M9f).
package dev.brights0ng.meteodyne.gametest;

import java.util.Optional;

import dev.brights0ng.meteodyne.Meteodyne;
import dev.brights0ng.meteodyne.heat.world.HeatPowerData;
import dev.brights0ng.meteodyne.heat.world.HeatTables;
import dev.brights0ng.paradynelib.gametest.GameTestStructures;
import dev.brights0ng.paradynelib.heat.air.AirGrid;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Weather phase 8f-2: the heat tables and cells. Its region tests went with LEGACY (M9f, decision 10): the sealed room
 * and the hole to the sky are ported to AIRFLOW ({@code AirflowRoomGameTests}); the rest are covered by AIRFLOW's own.
 */
@GameTestHolder(Meteodyne.MODID)
@PrefixGameTestTemplate(false)
public final class HeatAirGameTests {

    private static final String SCRATCH = GameTestStructures.EMPTY;
    /** One batch for all (it runs before the default batch, which holds an unrelated hang as of 2026-10-15). */
    private static final String BATCH = "heat_air_room";

    private static Optional<Block> block(String id) {
        return BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(id));
    }

    private static final BlockState LIT = Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true);
    private static final BlockState OUT = Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, false);

    // ---- tables ----

    @GameTest(template = SCRATCH, batch = BATCH)
    public static void theTablesAreSeeded(GameTestHelper helper) {
        HeatPowerData.Variant fire = HeatTables.power(LIT);
        helper.assertTrue(fire != null && fire.power() == 1.0 && fire.radiant() == 0.5 && fire.inAir() && !fire.natural(),
                "a lit campfire: power 1, half radiant, placed");
        helper.assertTrue(HeatTables.power(OUT) == null, "an unlit campfire is nothing");
        HeatPowerData.Variant lava = HeatTables.power(Blocks.LAVA.defaultBlockState());
        helper.assertTrue(lava != null && lava.natural() && lava.perFace() && lava.power() == 3.0, "lava: natural, per face, 3");
        HeatPowerData.Variant glow = HeatTables.power(Blocks.GLOWSTONE.defaultBlockState());
        helper.assertTrue(glow != null && !glow.inAir(), "glowstone: radiant only");
        helper.assertTrue(HeatTables.power(Blocks.TORCH.defaultBlockState()) == null, "torches are not sources");
        HeatPowerData.Variant soul = HeatTables.power(Blocks.SOUL_CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
        helper.assertTrue(soul != null && Math.abs(soul.power() - 1.1) < 1e-9, "soul campfire 10% hotter");

        helper.assertTrue(HeatTables.insulation(Blocks.WHITE_WOOL).conductance() == 0.1, "wool insulates");
        helper.assertTrue(HeatTables.insulation(Blocks.OAK_PLANKS).conductance() == 0.25, "wood");
        helper.assertTrue(HeatTables.insulation(Blocks.GLASS).conductance() == 2.5, "glass");
        helper.assertTrue(HeatTables.insulation(Blocks.STONE).conductance() == 1.0, "stone, by default");

        // Air limits (Bright, 2026-10-15): lava +60 above the outside air; the icebox never below 0 C
        helper.assertTrue(HeatTables.offsetLimit(Blocks.LAVA.defaultBlockState(), lava, 10) == 60, "lava at most +60");
        helper.assertTrue(HeatTables.offsetLimit(LIT, fire, 10) == 45, "a campfire at most +45");
        block("cold_sweat:icebox").ifPresent(box -> {
            BlockState frosted = box.defaultBlockState();
            for (var p : box.getStateDefinition().getProperties()) {
                if (p.getName().equals("frosted")) {
                    frosted = setTrue(frosted, p);
                }
            }
            HeatPowerData.Variant v = HeatTables.power(frosted);
            helper.assertTrue(v != null && HeatTables.offsetLimit(frosted, v, 10) == -10,
                    "an icebox on a 10 C day cools at most to 0 C");
        });
        helper.succeed();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState setTrue(BlockState s, net.minecraft.world.level.block.state.properties.Property p) {
        return s.setValue(p, (Comparable) p.getValue("true").orElseThrow());
    }

    @GameTest(template = SCRATCH, batch = BATCH)
    public static void cellsFollowTheBlocksShapes(GameTestHelper helper) {
        HeatTables.Cell stone = HeatTables.cell(Blocks.STONE.defaultBlockState());
        helper.assertTrue(stone.kind() == AirGrid.SOLID && stone.openFaces() == 0, "stone: closed solid");
        helper.assertTrue(HeatTables.cell(Blocks.AIR.defaultBlockState()).kind() == AirGrid.AIR, "air");
        helper.assertTrue(HeatTables.cell(Blocks.TORCH.defaultBlockState()).kind() == AirGrid.AIR, "a torch lets air by");
        HeatTables.Cell slab = HeatTables.cell(Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
        helper.assertTrue(slab.kind() == AirGrid.SOLID && (slab.openFaces() & AirGrid.DOWN) == 0
                        && (slab.openFaces() & AirGrid.UP) != 0 && (slab.openFaces() & AirGrid.EAST) != 0,
                "a bottom slab: closed below, open above and to the sides: " + slab.openFaces());
        HeatTables.Cell water = HeatTables.cell(Blocks.WATER.defaultBlockState());
        helper.assertTrue(water.kind() == AirGrid.SOLID && water.conductance() == 1.5f && water.capacity() == 2.0f,
                "water: a solid of water");
        HeatTables.Cell wool = HeatTables.cell(Blocks.WHITE_WOOL.defaultBlockState());
        helper.assertTrue(wool.conductance() == 0.1f, "wool's material");
        helper.succeed();
    }
}
