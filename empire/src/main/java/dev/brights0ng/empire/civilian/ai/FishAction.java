// Written by Gemini.
package dev.brights0ng.empire.civilian.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import javax.annotation.Nullable;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.civilian.CivilianFishingHook;
import dev.brights0ng.empire.civilian.CivilianFulfilmentMeters;
import dev.brights0ng.empire.rules.CivilianPreferences.Activity;
import dev.brights0ng.empire.rules.CivilianSkill;
import dev.brights0ng.empire.rules.CivilianSkills;
import dev.brights0ng.empire.rules.FisherUtility;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;

/**
 * Shared Level-4 fishing primitive used by both {@link dev.brights0ng.empire.rules.Occupation#FISHER} work and
 * {@link Activity#FISHING} hobby (Bright, 2026-11-27).
 *
 * <p>Equips a fishing rod, faces the water target, casts a {@link CivilianFishingHook}, waits for a bite (scaled by
 * water size, Lure enchantments, rain, fine-work speed, Fulfilment productivity, and {@link CivilianSkill#ANGLING}),
 * reels in via vanilla's fishing loot pipeline with Angling skill-gated junk/treasure/fish odds, catches the flying
 * {@link ItemEntity} into pockets (or reports an escaped flopping fish on a rookie fumble), and applies skill-scaled
 * rod durability, exhaustion, and Angling XP.
 */
public final class FishAction implements CivilianAction {

    private static final int AIM_TICKS = 10;
    private static final int MAX_FLYING_WAIT_TICKS = 100;
    private static final int MAX_COLLECT_TICKS = 28;
    private static final double COLLECT_CLOSE_DIST_SQ = 2.0 * 2.0;
    private static final double COLLECT_LATE_DIST_SQ = 4.0 * 4.0;

    private enum Phase {
        AIMING,
        WAITING,
        COLLECTING
    }

    private final Vec3 targetWaterSurface;
    private final int waterBlocks;
    private final boolean workMode;

    private Phase phase = Phase.AIMING;
    private int phaseTicks;
    private int biteReactionTicks = -1;
    private boolean recordedHobbyDay;
    @Nullable
    private CivilianFishingHook hook;
    private final List<ItemEntity> flyingDrops = new ArrayList<>();
    @Nullable
    private Mob escapedFish;
    private boolean droppedOverflow;
    private boolean fumbled;
    @Nullable
    private CivilianFishingHook.RetrieveOutcome lastOutcome;

    public FishAction(Vec3 targetWaterSurface, int waterBlocks, boolean workMode) {
        this.targetWaterSurface = Objects.requireNonNull(targetWaterSurface, "targetWaterSurface");
        this.waterBlocks = Math.max(1, waterBlocks);
        this.workMode = workMode;
    }

    @Nullable
    public CivilianFishingHook hook() {
        return hook != null && hook.isAlive() ? hook : null;
    }

    @Nullable
    public Mob escapedFish() {
        return escapedFish != null && escapedFish.isAlive() ? escapedFish : null;
    }

    public boolean droppedOverflow() {
        return droppedOverflow;
    }

    public boolean fumbled() {
        return fumbled;
    }

    @Nullable
    public CivilianFishingHook.RetrieveOutcome lastOutcome() {
        return lastOutcome;
    }

    @Override
    public String name() {
        return switch (phase) {
            case AIMING -> workMode ? "fish_aim" : "hobby_fishing(aim)";
            case WAITING -> workMode ? "fish_wait" : "hobby_fishing(wait)";
            case COLLECTING -> workMode ? "fish_reel" : "hobby_fishing(reel)";
        };
    }

    @Override
    public void start(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        civ.getNavigation().stop();
        civ.clearFishingHook();
        phase = Phase.AIMING;
        phaseTicks = 0;
        biteReactionTicks = -1;
        recordedHobbyDay = false;
        hook = null;
        flyingDrops.clear();
        escapedFish = null;
        droppedOverflow = false;
        fumbled = false;
        lastOutcome = null;
        EquipAction.equipFromPockets(civ, FishingItems::isFishingRod);
    }

    @Override
    public Status tick(AiContext ctx) {
        ServerLevel level = ctx.level();
        CivilianEntity civ = ctx.civilian();

        creditActivityTick(ctx);

        if (phase != Phase.COLLECTING) {
            ItemStack held = civ.getMainHandItem();
            if (!FishingItems.isFishingRod(held)) {
                if (!EquipAction.equipFromPockets(civ, FishingItems::isFishingRod)) {
                    return Status.FAILED;
                }
            }
        }

        return switch (phase) {
            case AIMING -> tickAiming(level, civ);
            case WAITING -> tickWaiting(level, civ);
            case COLLECTING -> tickCollecting(level, civ);
        };
    }

    @Override
    public void stop(AiContext ctx) {
        if (hook != null && !hook.isRemoved()) {
            hook.discard();
        }
        hook = null;
        ctx.civilian().clearFishingHook();
        flyingDrops.clear();
    }

    @Override
    public boolean canYieldCleanly() {
        return phase != Phase.COLLECTING && biteReactionTicks < 0;
    }

    private void creditActivityTick(AiContext ctx) {
        CivilianEntity civ = ctx.civilian();
        if (workMode) {
            civ.schedule().addWorkDoneTicks(1);
        } else {
            if (civ.fulfilment().preferences().likesActivity(Activity.FISHING)) {
                civ.fulfilment().recordLikedHobbyTicks(1L);
            }
            if (!recordedHobbyDay) {
                civ.schedule().recordHobbyPerformed(Activity.FISHING, ctx.scheduleDay());
                recordedHobbyDay = true;
            }
        }
    }

    private Status tickAiming(ServerLevel level, CivilianEntity civ) {
        faceToward(civ, targetWaterSurface.x, targetWaterSurface.y, targetWaterSurface.z);
        phaseTicks++;
        if (phaseTicks < AIM_TICKS) {
            return Status.RUNNING;
        }
        ItemStack rod = civ.getMainHandItem();
        if (!FishingItems.isFishingRod(rod)) {
            return Status.FAILED;
        }

        double anglingLevel = civ.skills().level(CivilianSkill.ANGLING);
        double fineSpeed = civ.derivedStats().fineWorkSpeedMultiplier();
        double productivity = CivilianFulfilmentMeters.evaluate(level, civ).productivity();
        int lureTicks = (int) (EnchantmentHelper.getFishingTimeReduction(level, rod, civ) * 20.0F);
        int luckBonus = EnchantmentHelper.getFishingLuckBonus(level, rod, civ);

        level.playSound(null, civ.getX(), civ.getY(), civ.getZ(),
                SoundEvents.FISHING_BOBBER_THROW, SoundSource.NEUTRAL,
                0.5F, 0.4F / (level.getRandom().nextFloat() * 0.4F + 0.8F));
        civ.swing(InteractionHand.MAIN_HAND);
        civ.gameEvent(GameEvent.ITEM_INTERACT_START);

        hook = new CivilianFishingHook(
                civ, level, targetWaterSurface, waterBlocks,
                fineSpeed, productivity, anglingLevel, lureTicks, luckBonus, workMode);
        level.addFreshEntity(hook);
        phase = Phase.WAITING;
        phaseTicks = 0;
        biteReactionTicks = -1;
        return Status.RUNNING;
    }

    private Status tickWaiting(ServerLevel level, CivilianEntity civ) {
        if (hook == null || !hook.isAlive()) {
            civ.clearFishingHook();
            hook = null;
            return Status.FAILED;
        }
        phaseTicks++;
        faceToward(civ, hook.getX(), hook.getY() + 0.1, hook.getZ());

        if (!hook.isBobbing() && phaseTicks >= MAX_FLYING_WAIT_TICKS) {
            hook.discard();
            hook = null;
            civ.clearFishingHook();
            return Status.FAILED;
        }

        if (hook.isBiting()) {
            if (biteReactionTicks < 0) {
                // Brief realistic human reaction window so the splash & bobber dip are visible before reeling in.
                double skill = civ.skills().level(CivilianSkill.ANGLING);
                int maxDelay = Math.max(4, (int) Math.round(10.0 - 5.0 * skill));
                int avail = Math.max(2, hook.nibbleTicks() - 2);
                biteReactionTicks = Math.min(avail, 3 + civ.getRandom().nextInt(Math.max(1, maxDelay - 2)));
            }
            biteReactionTicks--;
            if (biteReactionTicks <= 0) {
                return reelIn(level, civ);
            }
        } else {
            biteReactionTicks = -1;
        }
        return Status.RUNNING;
    }

    private Status reelIn(ServerLevel level, CivilianEntity civ) {
        ItemStack rod = civ.getMainHandItem();
        double anglingLevel = civ.skills().level(CivilianSkill.ANGLING);
        fumbled = civ.getRandom().nextDouble() < civ.currentFumbleChance(CivilianSkill.ANGLING);

        civ.swing(InteractionHand.MAIN_HAND);
        CivilianFishingHook.RetrieveResult result = hook.retrieve(rod, fumbled);
        hook = null;
        lastOutcome = result.outcome();

        // Standard skill-scaled tool durability saving (100% at 0.0 -> 25% at 1.0, matching Farming).
        if (result.rodDamage() > 0 && !rod.isEmpty() && rod.isDamageableItem()) {
            double durChance = CivilianSkills.toolDurabilityChance(anglingLevel);
            if (durChance >= 1.0 || civ.getRandom().nextDouble() < durChance) {
                rod.hurtAndBreak(result.rodDamage(), civ, EquipmentSlot.MAINHAND);
            }
        }

        // Exhaustion scaled by trait activity multiplier and Angling skill.
        double skillExh = CivilianSkills.exhaustionMultiplier(anglingLevel);
        civ.food().addExhaustion((float) (FisherUtility.FISH_CAST_EXHAUSTION
                * civ.derivedStats().activityExhaustionMultiplier() * skillExh));

        // Award Angling XP (attempt XP on missed bite, full catch XP on landed catch or hooked-then-escaped fish).
        double baseXp = result.outcome() == CivilianFishingHook.RetrieveOutcome.FUMBLE_MISSED
                ? CivilianSkills.FISH_CATCH_BASE_XP * CivilianSkills.FUMBLE_ATTEMPT_XP_FACTOR
                : CivilianSkills.FISH_CATCH_BASE_XP;
        civ.awardSkillActionXp(level, CivilianSkill.ANGLING, baseXp);

        if (result.outcome() == CivilianFishingHook.RetrieveOutcome.FUMBLE_ESCAPED_FISH) {
            escapedFish = result.escapedFish();
            return Status.SUCCEEDED;
        }
        if (result.outcome() == CivilianFishingHook.RetrieveOutcome.FUMBLE_MISSED
                || result.spawnedDrops().isEmpty()) {
            return Status.SUCCEEDED;
        }

        flyingDrops.clear();
        flyingDrops.addAll(result.spawnedDrops());
        phase = Phase.COLLECTING;
        phaseTicks = 0;
        return Status.RUNNING;
    }

    private Status tickCollecting(ServerLevel level, CivilianEntity civ) {
        phaseTicks++;
        boolean anyStillFlying = false;
        for (int i = flyingDrops.size() - 1; i >= 0; i--) {
            ItemEntity drop = flyingDrops.get(i);
            if (!drop.isAlive() || drop.getItem().isEmpty()) {
                flyingDrops.remove(i);
                continue;
            }
            double distSq = drop.distanceToSqr(civ);
            boolean readyToCatch = distSq <= COLLECT_CLOSE_DIST_SQ
                    || (phaseTicks >= 12 && (drop.onGround() || distSq <= COLLECT_LATE_DIST_SQ))
                    || phaseTicks >= MAX_COLLECT_TICKS;
            if (readyToCatch) {
                ItemStack stack = drop.getItem().copy();
                int space = TransferItemsAction.availableSpaceFor(civ.inventory(), stack);
                if (space <= 0) {
                    droppedOverflow = true;
                    flyingDrops.remove(i);
                } else if (space < stack.getCount()) {
                    ItemStack toTake = stack.split(space);
                    civ.inventory().addItem(toTake);
                    drop.setItem(stack);
                    droppedOverflow = true;
                    level.playSound(null, civ.getX(), civ.getY(), civ.getZ(),
                            SoundEvents.ITEM_PICKUP, SoundSource.NEUTRAL, 0.25F,
                            ((civ.getRandom().nextFloat() - civ.getRandom().nextFloat()) * 0.7F + 1.0F) * 2.0F);
                    civ.syncNeedsToRecord();
                    flyingDrops.remove(i);
                } else {
                    civ.inventory().addItem(stack);
                    drop.discard();
                    level.playSound(null, civ.getX(), civ.getY(), civ.getZ(),
                            SoundEvents.ITEM_PICKUP, SoundSource.NEUTRAL, 0.25F,
                            ((civ.getRandom().nextFloat() - civ.getRandom().nextFloat()) * 0.7F + 1.0F) * 2.0F);
                    civ.syncNeedsToRecord();
                    flyingDrops.remove(i);
                }
            } else {
                anyStillFlying = true;
            }
        }
        return anyStillFlying ? Status.RUNNING : Status.SUCCEEDED;
    }

    /** Turns head and body smoothly out towards the water target / bobber while standing still to fish. */
    private static void faceToward(CivilianEntity civ, double tx, double ty, double tz) {
        civ.getLookControl().setLookAt(tx, ty, tz, 30.0F, 30.0F);
        double dx = tx - civ.getX();
        double dz = tz - civ.getZ();
        if (dx * dx + dz * dz > 1e-4) {
            float targetYaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
            float nextYaw = Mth.approachDegrees(civ.yBodyRot, targetYaw, 20.0F);
            civ.setYRot(nextYaw);
            civ.setYBodyRot(nextYaw);
        }
    }
}
