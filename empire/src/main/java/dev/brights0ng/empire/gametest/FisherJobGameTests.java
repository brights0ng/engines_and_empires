// Written by Gemini.
package dev.brights0ng.empire.gametest;

import java.util.ArrayList;
import java.util.List;

import dev.brights0ng.empire.Empire;
import dev.brights0ng.empire.EmpireContent;
import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.civilian.CivilianFishingHook;
import dev.brights0ng.empire.civilian.CivilianOccupations;
import dev.brights0ng.empire.civilian.CivilianRoster;
import dev.brights0ng.empire.civilian.CivilianSpawning;
import dev.brights0ng.empire.civilian.ai.AiContext;
import dev.brights0ng.empire.civilian.ai.ChaseEscapedFishAction;
import dev.brights0ng.empire.civilian.ai.CivilianAction;
import dev.brights0ng.empire.civilian.ai.FishWorkScanner;
import dev.brights0ng.empire.civilian.ai.FishingItems;
import dev.brights0ng.empire.data.EmpireRecord;
import dev.brights0ng.empire.data.EmpireSavedData;
import dev.brights0ng.empire.data.RegionRecord;
import dev.brights0ng.empire.region.FisheryRegionScanner;
import dev.brights0ng.empire.rules.ChunkKeys;
import dev.brights0ng.empire.rules.CivilianPreferences;
import dev.brights0ng.empire.rules.CivilianPreferences.Activity;
import dev.brights0ng.empire.rules.CivilianSkill;
import dev.brights0ng.empire.rules.CivilianTraits;
import dev.brights0ng.empire.rules.Occupation;
import dev.brights0ng.empire.rules.RegionOrigin;
import dev.brights0ng.empire.rules.RoomLabel;
import dev.brights0ng.empire.rules.ScheduleClock;
import dev.brights0ng.paradynelib.gametest.GameTestStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Cod;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Integration tests for {@link Occupation#FISHER} job mechanics, {@link CivilianFishingHook}, Angling skill/fumbles,
 * end-of-shift rod retention for hobby fishers, hobby fishing rod gate, and raw-fish / pufferfish eating guards.
 */
@GameTestHolder(Empire.MODID)
@PrefixGameTestTemplate(false)
public final class FisherJobGameTests {

    private static final long TEST_DAY = 30L;

    private static long dayTimeFor(long day, int tickOfDay) {
        return day * ScheduleClock.DAY_TICKS + ScheduleClock.MIDNIGHT_OFFSET + tickOfDay;
    }

    private static BlockPos mainPos(GameTestHelper helper) {
        return helper.absolutePos(new BlockPos(4, 2, 4));
    }

    private static BlockPos openSkyBase(GameTestHelper helper) {
        BlockPos main = mainPos(helper);
        return new BlockPos(main.getX() + 10, main.getY(), main.getZ() + 4);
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

    private static CivilianEntity citizen(GameTestHelper helper, EmpireRecord empire, BlockPos pos) {
        CivilianEntity c = CivilianSpawning.spawn(helper.getLevel(), Vec3.atBottomCenterOf(pos), null);
        c.setTraits(CivilianTraits.NEUTRAL);
        c.skills().setAllLevels(0.50); // Competent baseline (no rookie fumbles unless explicitly lowered)
        CivilianRoster.recruit(c, empire, helper.getLevel());
        return c;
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

    /** Builds a clean fishery: stone pad + barrel + 3x1 oak dock beside a 4x4 open-sky pond (16 waters). */
    private static RegionRecord buildFishery(ServerLevel level, EmpireSavedData data, EmpireRecord empire,
                                             BlockPos base, List<BlockPos> placed) {
        // Walkable shore floor around barrel & dock approach.
        for (int dx = -2; dx <= 1; dx++) {
            for (int dz = -2; dz <= 4; dz++) {
                setBlock(level, base.offset(dx, -1, dz), Blocks.GRASS_BLOCK.defaultBlockState(), placed);
                for (int dy = 0; dy <= 3; dy++) {
                    BlockPos air = base.offset(dx, dy, dz);
                    if (!level.getBlockState(air).isAir()) {
                        setBlock(level, air, Blocks.AIR.defaultBlockState(), placed);
                    }
                }
            }
        }
        // 4x4 water pond east of shore.
        for (int dx = 2; dx <= 5; dx++) {
            for (int dz = -1; dz <= 2; dz++) {
                setBlock(level, base.offset(dx, -2, dz), Blocks.STONE.defaultBlockState(), placed);
                setBlock(level, base.offset(dx, -1, dz), Blocks.WATER.defaultBlockState(), placed);
                for (int dy = 0; dy <= 3; dy++) {
                    BlockPos air = base.offset(dx, dy, dz);
                    if (!level.getBlockState(air).isAir()) {
                        setBlock(level, air, Blocks.AIR.defaultBlockState(), placed);
                    }
                }
            }
        }
        // Shed barrel at base; dock planks along x = 2 (over water edge).
        setBlock(level, base, Blocks.BARREL.defaultBlockState(), placed);
        BlockPos dockStart = base.offset(2, -1, 0);
        // Make dock at shore level (y = baseY - 1, bordering water at x = 3) so walking onto dock is flat!
        for (int dz = 0; dz <= 2; dz++) {
            setBlock(level, base.offset(2, -1, dz), Blocks.OAK_PLANKS.defaultBlockState(), placed);
        }

        FisheryRegionScanner.ScanResult scan = FisheryRegionScanner.scanNewFishery(
                level, data, empire, base, RegionOrigin.AUTO);
        if (!scan.succeeded()) {
            throw new IllegalStateException("Failed to build test fishery: " + scan.failure());
        }
        RegionRecord fishery = scan.region();
        data.addRegion(fishery);
        FisheryRegionScanner.AddRoomResult dockRes = FisheryRegionScanner.addRoom(
                level, data, empire, fishery, dockStart);
        if (!dockRes.succeeded()) {
            throw new IllegalStateException("Failed to add test dock: " + dockRes.failure());
        }
        return fishery;
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "fisher_fetch_cast_catch", timeoutTicks = 260)
    public static void fisherFetchesRodFromBarrelCastsBobberCatchesFishAndEarnsAnglingXp(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        long savedTime = level.getDayTime();
        List<BlockPos> placed = new ArrayList<>();
        EmpireRecord empire = found(helper, helper.makeMockPlayer(GameType.SURVIVAL));
        EmpireSavedData data = EmpireSavedData.of(level);

        level.setDayTime(dayTimeFor(TEST_DAY, ScheduleClock.mmss(6, 0)));
        BlockPos base = openSkyBase(helper);
        RegionRecord fishery = buildFishery(level, data, empire, base, placed);

        BarrelBlockEntity barrelBe = (BarrelBlockEntity) level.getBlockEntity(base);
        helper.assertTrue(barrelBe != null, "barrel block entity present");
        barrelBe.setItem(0, new ItemStack(Items.FISHING_ROD));

        CivilianEntity fisher = citizen(helper, empire, base.offset(-1, 0, 0));
        fisher.setPreferences(new CivilianPreferences(List.of("minecraft:bread"), List.of(Activity.READING)));
        fisher.skills().setLevel(CivilianSkill.ANGLING, 0.30); // Simple+ (no rookie fumbles)
        double xpBefore = fisher.skills().xp(CivilianSkill.ANGLING);

        CivilianOccupations.AssignResult assign = CivilianOccupations.assign(level, data, fisher, fishery);
        helper.assertTrue(assign.succeeded() && assign.occupation() == Occupation.FISHER, "assigned as FISHER");
        fisher.aiController().forceRebuildSchedule(level);

        boolean[] sawCast = {false};
        boolean[] stoodOnDock = {false};
        boolean[] facedOutTowardWaters = {false};
        boolean[] triggeredBite = {false};

        for (int t = 40; t <= 190; t += 10) {
            helper.runAtTickTime(t, () -> {
                CivilianFishingHook hook = fisher.activeFishingHook();
                if (hook != null && hook.isAlive()) {
                    sawCast[0] = true;
                    BlockPos underFeet = BlockPos.containing(fisher.getX(), fisher.getY() - 0.1, fisher.getZ());
                    if (fishery.hasRoomLabel(underFeet, RoomLabel.DOCK)) {
                        stoodOnDock[0] = true;
                    }
                    // Waters lie to the east (+X) of the dock; facing vector X component must point east (> 0.6).
                    double bodyYawRad = Math.toRadians(fisher.yBodyRot);
                    double lookX = -Math.sin(bodyYawRad);
                    if (lookX > 0.6) {
                        facedOutTowardWaters[0] = true;
                    }
                    if (!triggeredBite[0] && hook.isBobbing()) {
                        hook.triggerBiteForTest();
                        triggeredBite[0] = true;
                    }
                }
            });
        }

        // Also verify chooseRandomSpot picks randomly across reachable standable DOCK blocks.
        AiContext scanCtx = AiContext.of(level, fisher, data, empire);
        FishWorkScanner spotScanner = new FishWorkScanner();
        FishWorkScanner.FisherySnapshot snap = spotScanner.scan(scanCtx);
        java.util.Set<BlockPos> pickedDocks = new java.util.HashSet<>();
        for (int i = 0; i < 30; i++) {
            FishWorkScanner.FishingSpot chosen = FishWorkScanner.chooseRandomSpot(fisher, snap, java.util.Set.of(), null);
            helper.assertTrue(chosen != null && fishery.hasRoomLabel(chosen.dockPos(), RoomLabel.DOCK),
                    "random spot must be a valid DOCK block");
            pickedDocks.add(chosen.dockPos());
        }
        helper.assertTrue(pickedDocks.size() >= 2,
                "random dock selection visits multiple reachable dock tiles, picked=" + pickedDocks.size());

        helper.runAtTickTime(240, () -> {
            try {
                helper.assertTrue(sawCast[0], "fisher fetched rod from barrel, walked to dock, and cast CivilianFishingHook");
                helper.assertTrue(stoodOnDock[0],
                        "fisher was physically standing ON a DOCK block while casting");
                helper.assertTrue(facedOutTowardWaters[0],
                        "fisher faced out towards the open WATERS (+X) while fishing");
                helper.assertTrue(triggeredBite[0], "bobber landed in water and bobbed cleanly");
                helper.assertTrue(fisher.skills().xp(CivilianSkill.ANGLING) > xpBefore,
                        "catching awarded Angling skill XP: before=" + xpBefore + " after=" + fisher.skills().xp(CivilianSkill.ANGLING));
                int carriedCatches = 0;
                for (int i = 0; i < fisher.inventory().getContainerSize(); i++) {
                    if (FishingItems.isFishingCatch(fisher.inventory().getItem(i))) {
                        carriedCatches += fisher.inventory().getItem(i).getCount();
                    }
                }
                int storedCatches = 0;
                for (int i = 0; i < barrelBe.getContainerSize(); i++) {
                    if (FishingItems.isFishingCatch(barrelBe.getItem(i))) {
                        storedCatches += barrelBe.getItem(i).getCount();
                    }
                }
                helper.assertTrue(carriedCatches + storedCatches >= 1,
                        "at least 1 catch collected into pockets or barrel (carried=" + carriedCatches + ", stored=" + storedCatches + ")");
            } finally {
                level.setDayTime(savedTime);
                fisher.discard();
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "fisher_end_shift_rod", timeoutTicks = 220)
    public static void endShiftStowsRodUnlessFisherLikesHobbyFishing(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        long savedTime = level.getDayTime();
        List<BlockPos> placed = new ArrayList<>();
        EmpireRecord empire = found(helper, helper.makeMockPlayer(GameType.SURVIVAL));
        EmpireSavedData data = EmpireSavedData.of(level);

        level.setDayTime(dayTimeFor(TEST_DAY, ScheduleClock.mmss(6, 0)));
        BlockPos baseA = openSkyBase(helper);
        RegionRecord fisheryA = buildFishery(level, data, empire, baseA, placed);
        BarrelBlockEntity barrelA = (BarrelBlockEntity) level.getBlockEntity(baseA);

        // Fisher A does NOT enjoy hobby fishing -> must stow BOTH fish and rod at end of shift!
        CivilianEntity fisherA = citizen(helper, empire, baseA.offset(-1, 0, 0));
        fisherA.setPreferences(new CivilianPreferences(List.of("minecraft:bread"), List.of(Activity.READING)));
        fisherA.inventory().setItem(0, new ItemStack(Items.FISHING_ROD));
        fisherA.inventory().setItem(1, new ItemStack(Items.COD, 4));
        fisherA.inventory().setItem(2, new ItemStack(Items.BREAD, 2)); // personal meal stays!
        CivilianOccupations.assign(level, data, fisherA, fisheryA);
        fisherA.aiController().forceRebuildSchedule(level);

        // Complete work quota at tick 25 so fisherA enters end-of-shift stowage cleanly!
        helper.runAtTickTime(25, () -> fisherA.schedule().addWorkDoneTicks(fisherA.schedule().workQuotaTicks()));

        // Also verify Fisher B who DOES like Activity.FISHING keeps 1 rod while stowing catches!
        // Placed 20 blocks west (still inside 3x3 staked chunks and outside the 7x7 barrier roof) so the two fishers
        // never trigger a random preemptive socialize break; Activity.FISHING is applied at tick 10 once WORK starts
        // so low initial fulfilment never diverts Fisher B into a preemptive hobby break before the shift begins.
        BlockPos main = mainPos(helper);
        BlockPos baseB = new BlockPos(main.getX() - 10, main.getY(), main.getZ() + 4);
        RegionRecord fisheryB = buildFishery(level, data, empire, baseB, placed);
        BarrelBlockEntity barrelB = (BarrelBlockEntity) level.getBlockEntity(baseB);
        CivilianEntity fisherB = citizen(helper, empire, baseB.offset(-1, 0, 0));
        fisherB.setPreferences(new CivilianPreferences(List.of("minecraft:bread"), List.of(Activity.READING)));
        fisherB.inventory().setItem(0, new ItemStack(Items.FISHING_ROD));
        fisherB.inventory().setItem(1, new ItemStack(Items.SALMON, 3));
        CivilianOccupations.assign(level, data, fisherB, fisheryB);
        fisherB.aiController().forceRebuildSchedule(level);
        helper.runAtTickTime(10, () -> fisherB.setPreferences(
                new CivilianPreferences(List.of("minecraft:bread"), List.of(Activity.FISHING))));
        helper.runAtTickTime(25, () -> fisherB.schedule().addWorkDoneTicks(fisherB.schedule().workQuotaTicks()));

        helper.runAtTickTime(200, () -> {
            try {
                // Fisher A stowed cod AND rod, kept personal bread.
                helper.assertTrue(countInBarrel(barrelA, Items.COD) == 4, "fisherA stowed all 4 cod");
                helper.assertTrue(countInBarrel(barrelA, Items.FISHING_ROD) == 1, "non-hobby fisherA stowed rod");
                helper.assertTrue(fisherA.inventory().countItem(Items.BREAD) == 2, "fisherA kept personal bread");

                // Fisher B stowed salmon, KEPT fishing rod for hobby fishing!
                helper.assertTrue(countInBarrel(barrelB, Items.SALMON) == 3, "fisherB stowed all 3 salmon");
                helper.assertTrue(countInBarrel(barrelB, Items.FISHING_ROD) == 0, "hobby fisherB did NOT stow rod");
                helper.assertTrue(FishingItems.isFishingRod(fisherB.getMainHandItem())
                                || fisherB.inventory().countItem(Items.FISHING_ROD) == 1,
                        "hobby fisherB retained fishing rod in pockets/hand");
            } finally {
                level.setDayTime(savedTime);
                fisherA.discard();
                fisherB.discard();
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "fisher_chase_escaped_fish", timeoutTicks = 140)
    public static void fisherChasesAndManuallyKillsEscapedFloppingFish(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        List<BlockPos> placed = new ArrayList<>();
        EmpireRecord empire = found(helper, helper.makeMockPlayer(GameType.SURVIVAL));
        EmpireSavedData data = EmpireSavedData.of(level);

        BlockPos base = openSkyBase(helper);
        // Fenced 7x7 plank dock pad so the flopping fish stays on the dock while the fisher chases it with live navigation.
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                setBlock(level, base.offset(dx, -1, dz), Blocks.OAK_PLANKS.defaultBlockState(), placed);
                if (Math.abs(dx) == 3 || Math.abs(dz) == 3) {
                    setBlock(level, base.offset(dx, 0, dz), Blocks.OAK_FENCE.defaultBlockState(), placed);
                }
            }
        }
        CivilianEntity fisher = citizen(helper, empire, base);
        // Keep Mob navigation/moveControl active (no setNoAi) while clearing ambient goals so ChaseEscapedFishAction drives movement.
        fisher.goalSelector.removeAllGoals(g -> true);

        // 1. Verify rookie fumble retrieve produces both FUMBLE_MISSED and FUMBLE_ESCAPED_FISH (spawning a live fish mob).
        ItemStack rod = new ItemStack(Items.FISHING_ROD);
        boolean sawMissed = false;
        Mob spawnedFromFumble = null;
        for (int attempt = 0; attempt < 40 && (!sawMissed || spawnedFromFumble == null); attempt++) {
            CivilianFishingHook hook = new CivilianFishingHook(
                    fisher, level, Vec3.atCenterOf(base.offset(1, 0, 0)),
                    100, 1.0, 1.0, 0.50, 0, 0, true);
            hook.moveTo(base.getX() + 1.5, base.getY() + 0.2, base.getZ() + 0.5, 0.0F, 0.0F);
            hook.triggerBiteForTest();
            CivilianFishingHook.RetrieveResult res = hook.retrieve(rod, true);
            if (res.outcome() == CivilianFishingHook.RetrieveOutcome.FUMBLE_MISSED) {
                sawMissed = true;
            } else if (res.outcome() == CivilianFishingHook.RetrieveOutcome.FUMBLE_ESCAPED_FISH
                    && res.escapedFish() != null) {
                if (spawnedFromFumble == null) {
                    spawnedFromFumble = res.escapedFish();
                } else {
                    res.escapedFish().discard();
                }
            }
        }
        helper.assertTrue(sawMissed, "rookie angling fumble can miss the catch completely");
        helper.assertTrue(spawnedFromFumble != null && spawnedFromFumble.isAlive(),
                "rookie angling fumble can drop a live flopping fish entity off the line");
        spawnedFromFumble.discard();

        // 2. Verify ChaseEscapedFishAction walks after a live flopping Cod on the dock, kills it manually, and drops raw cod.
        Cod floppingCod = EntityType.COD.create(level);
        helper.assertTrue(floppingCod != null, "cod entity created");
        floppingCod.moveTo(base.getX() + 1.5, base.getY(), base.getZ() + 0.5, 0.0F, 0.0F);
        level.addFreshEntity(floppingCod);

        AiContext ctx = AiContext.of(level, fisher, data, empire);
        ChaseEscapedFishAction chase = new ChaseEscapedFishAction(floppingCod, true);
        chase.start(ctx);

        boolean[] killed = {false};
        for (int t = 1; t <= 110; t++) {
            helper.runAtTickTime(t, () -> {
                if (!killed[0]) {
                    CivilianAction.Status s = chase.tick(ctx);
                    if (s == CivilianAction.Status.SUCCEEDED) {
                        killed[0] = true;
                        chase.stop(ctx);
                    }
                }
            });
        }

        helper.runAtTickTime(120, () -> {
            try {
                helper.assertTrue(killed[0] && !floppingCod.isAlive(), "fisher manually killed flopping escaped cod");
                List<ItemEntity> drops = level.getEntitiesOfClass(ItemEntity.class, new AABB(base).inflate(4.5));
                helper.assertTrue(drops.stream().anyMatch(d -> d.getItem().is(Items.COD)),
                        "killed escaped cod dropped raw cod item on the dock");
            } finally {
                fisher.discard();
                if (floppingCod.isAlive()) floppingCod.discard();
                for (ItemEntity d : level.getEntitiesOfClass(ItemEntity.class, new AABB(base).inflate(4.5))) {
                    d.discard();
                }
                disband(helper, empire);
                clearBlocks(level, placed);
            }
            helper.succeed();
        });
    }

    @GameTest(template = GameTestStructures.EMPTY, batch = "fisher_hobby_and_raw_fish_guard", timeoutTicks = 120)
    public static void hobbyFishingRequiresRodAndRawFishAndPufferfishEatingGuardsWork(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        long savedTime = level.getDayTime();
        List<BlockPos> placed = new ArrayList<>();
        EmpireRecord empire = found(helper, helper.makeMockPlayer(GameType.SURVIVAL));
        EmpireSavedData data = EmpireSavedData.of(level);

        level.setDayTime(dayTimeFor(TEST_DAY, ScheduleClock.mmss(6, 0)));
        BlockPos main = mainPos(helper);
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                setBlock(level, main.offset(dx, -1, dz), Blocks.GRASS_BLOCK.defaultBlockState(), placed);
            }
        }
        // Pond beside main so fishing shore exists.
        for (int dx = 2; dx <= 5; dx++) {
            for (int dz = -1; dz <= 2; dz++) {
                setBlock(level, main.offset(dx, -2, dz), Blocks.STONE.defaultBlockState(), placed);
                setBlock(level, main.offset(dx, -1, dz), Blocks.WATER.defaultBlockState(), placed);
            }
        }

        CivilianEntity c = citizen(helper, empire, main);
        c.setPreferences(new CivilianPreferences(List.of("minecraft:bread"), List.of(Activity.FISHING)));
        AiContext ctx = AiContext.of(level, c, data, empire);

        try {
            // 1. Without a fishing rod, hobby fishing spot is unavailable.
            helper.assertTrue(c.aiController().locations().resolveFishingSpot(ctx) == null,
                    "hobby fishing unavailable without a fishing rod");

            // 2. With a fishing rod, hobby fishing spot resolves!
            c.inventory().setItem(0, new ItemStack(Items.FISHING_ROD));
            helper.assertTrue(c.aiController().locations().resolveFishingSpot(ctx) != null,
                    "hobby fishing spot available once carrying a fishing rod");

            // 3. Raw fish is NOT eaten casually above emergency threshold (food=14), while cooked bread IS.
            c.inventory().clearContent();
            c.setFood(14, 0.0F);
            c.inventory().setItem(0, new ItemStack(Items.COD, 2));
            c.inventory().setItem(1, new ItemStack(Items.PUFFERFISH, 2));
            helper.assertFalse(c.hasFittingPocketFood(),
                    "raw cod & pufferfish are not eaten casually at food=14");

            // 4. At emergency hunger (food=4), pufferfish alone is STILL never eaten!
            c.inventory().clearContent();
            c.setFood(4, 0.0F);
            c.inventory().setItem(0, new ItemStack(Items.PUFFERFISH, 2));
            helper.assertFalse(c.hasFittingPocketFood(), "pufferfish is NEVER eaten even at emergency hunger");

            // 5. At emergency hunger (food=4), raw cod IS allowed as an emergency fallback.
            c.inventory().setItem(1, new ItemStack(Items.COD, 1));
            helper.assertTrue(c.hasFittingPocketFood(), "raw cod allowed as emergency fallback at food=4");
        } finally {
            level.setDayTime(savedTime);
            c.discard();
            disband(helper, empire);
            clearBlocks(level, placed);
        }
        helper.succeed();
    }

    private static int countInBarrel(BarrelBlockEntity barrel, net.minecraft.world.item.Item item) {
        int total = 0;
        for (int i = 0; i < barrel.getContainerSize(); i++) {
            ItemStack s = barrel.getItem(i);
            if (s.is(item)) {
                total += s.getCount();
            }
        }
        return total;
    }

    private FisherJobGameTests() {
    }
}
