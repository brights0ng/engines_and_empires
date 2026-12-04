// Ported by Claude (M9f): from HeatAirGameTests (weather phase 8f-2), the sealed room and the hole to the sky, on AIRFLOW.
package dev.brights0ng.meteodyne.airflow;

import dev.brights0ng.meteodyne.Meteodyne;
import dev.brights0ng.paradynelib.gametest.GameTestStructures;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Weather phase 8f-2's room tests (HeatAirGameTests), ported to AIRFLOW (M9f, decision 10: the behaviour, on AIRFLOW's
 * model, stepped directly as {@link AirflowScenarios} are): a 5x3x5 sealed stone room around a lit campfire warms, is
 * warmer by the fire than in a corner at the same height and little outside, and cools once the fire is out; a hole in
 * its roof lets warmth out. The bars are LEGACY's; the measured values are logged as {@code Airflow room ...}.
 */
@GameTestHolder(Meteodyne.MODID)
@PrefixGameTestTemplate(false)
public final class AirflowRoomGameTests {

    private static final int N = 32, G = 8;
    private static final double OUT = 5;
    private static final AirflowScene.Outside STILL = (x, y, z, t) -> OUT;
    private static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private static final BlockState LIT = Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true);
    private static final BlockState OUT_FIRE = Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, false);

    /** The stone ground and the room: a 7x5x7 stone shell (5x3x5 air, x and z 13-17, y G to G+2), the fire in the middle. */
    private static AirflowScene room() {
        return new AirflowScene(N, N, N).fill(0, 0, 0, N - 1, G - 1, N - 1, STONE)
                .shell(12, G - 1, 12, 18, G + 3, 18, STONE).set(15, G, 15, LIT);
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "airflow_room_sealed")
    public static void aSealedRoomWarmsAroundALitCampfireAndCoolsWhenItGoesOut(GameTestHelper helper) {
        AirflowScene.Run run = room().build(STILL, 0, 0).until(600);
        // At the same height (warm air gathers under the ceiling)
        double corner = run.offset(13, G + 1, 13), byFire = run.offset(15, G + 1, 15), outside = run.offset(15, G + 6, 4);
        // The cell change and the source change, as the manager hears a fire going out (the cell stays a campfire)
        run.change(15, G, 15, OUT_FIRE).power(15, G, 15, OUT_FIRE).until(1200);
        double after = run.offset(13, G + 1, 13);
        Meteodyne.LOGGER.info("Airflow room sealed: corner {}, by the fire {}, outside {} at 10 min; corner {} 10 min "
                + "after the fire went out", corner, byFire, outside, after);
        helper.assertTrue(corner > 3, "the room is warm after 10 minutes: " + corner);
        helper.assertTrue(byFire > corner, "warmer by the fire: " + byFire + " / " + corner);
        helper.assertTrue(outside < corner * 0.3, "outside the room, little: " + outside);
        helper.assertTrue(after < corner * 0.2, "ten minutes after the fire went out, it has cooled: " + after);
        helper.succeed();
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "airflow_room_hole")
    public static void aHoleToTheSkyLetsWarmthOut(GameTestHelper helper) {
        AirflowScene.Run run = room().build(STILL, 0, 0).until(1200);
        double sealed = run.offset(13, G + 1, 15);
        // The roof's middle 3 x 3 taken off: open sky over the fire
        for (int x = 14; x <= 16; x++) {
            for (int z = 14; z <= 16; z++) {
                run.change(x, G + 3, z, Blocks.AIR.defaultBlockState());
            }
        }
        run.until(2400);
        double open = run.offset(13, G + 1, 15);
        Meteodyne.LOGGER.info("Airflow room hole: sealed {}, open {}", sealed, open);
        helper.assertTrue(open < sealed * 0.85, "a hole in the roof loses warmth: " + open + " of " + sealed);
        helper.succeed();
    }

    private AirflowRoomGameTests() {
    }
}
