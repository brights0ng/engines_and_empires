// Written by Gemini.
package dev.brights0ng.empire.civilian;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import dev.brights0ng.empire.EmpireContent;
import dev.brights0ng.empire.civilian.ai.FishingItems;
import dev.brights0ng.empire.rules.CivilianSkills;
import dev.brights0ng.empire.rules.FisherUtility;
import dev.brights0ng.empire.rules.FisherUtility.CatchCategory;
import dev.brights0ng.empire.rules.FisherUtility.FumbleOutcome;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Civilian fishing bobber mirroring vanilla {@link net.minecraft.world.entity.projectile.FishingHook}'s exact
 * physics, water buoyancy, approach-wake/splash particles, biting tug, sounds, and {@link LootContextParamSets#FISHING}
 * loot pipeline for {@link CivilianEntity} owners (Bright, 2026-11-27).
 */
public class CivilianFishingHook extends Projectile {

    private static final EntityDataAccessor<Boolean> DATA_BITING =
            SynchedEntityData.defineId(CivilianFishingHook.class, EntityDataSerializers.BOOLEAN);

    private static final int MAX_DRY_LAND_TICKS = 80;
    private static final double MAX_OWNER_DIST_SQ = 1024.0;

    public enum RetrieveOutcome {
        NONE,
        CAUGHT_ITEMS,
        FUMBLE_MISSED,
        FUMBLE_ESCAPED_FISH
    }

    public record RetrieveResult(RetrieveOutcome outcome, @Nullable CatchCategory category,
                                 List<ItemEntity> spawnedDrops, @Nullable Mob escapedFish, int rodDamage) {

        public static final RetrieveResult NONE = new RetrieveResult(RetrieveOutcome.NONE, null, List.of(), null, 0);
    }

    private enum HookState {
        FLYING,
        BOBBING
    }

    private final RandomSource syncRandom = RandomSource.create();
    private HookState currentState = HookState.FLYING;
    private boolean biting;
    private int dryLandTicks;
    private int nibble;
    private int timeUntilLured;
    private int timeUntilHooked;
    private float fishAngle;

    // Fishing rate & loot parameters (server-side only).
    private int waterBlocks = 100;
    private double fineWorkSpeed = 1.0;
    private double productivity = 1.0;
    private double skillLevel = 0.25;
    private int lureReductionTicks;
    private int luckBonus;
    private boolean allowTreasure = true;

    public CivilianFishingHook(EntityType<? extends CivilianFishingHook> entityType, Level level) {
        super(entityType, level);
        this.noCulling = true;
    }

    /**
     * Creates a bobber cast by {@code owner} aimed along a smooth arc into {@code targetWaterSurface}.
     */
    public CivilianFishingHook(CivilianEntity owner, Level level, Vec3 targetWaterSurface,
                               int waterBlocks, double fineWorkSpeed, double productivity,
                               double skillLevel, int lureReductionTicks, int luckBonus, boolean allowTreasure) {
        this(EmpireContent.CIVILIAN_FISHING_BOBBER.get(), level);
        this.setOwner(owner);
        this.waterBlocks = Math.max(1, waterBlocks);
        this.fineWorkSpeed = fineWorkSpeed;
        this.productivity = productivity;
        this.skillLevel = skillLevel;
        this.lureReductionTicks = Math.max(0, lureReductionTicks);
        this.luckBonus = Math.max(0, luckBonus);
        this.allowTreasure = allowTreasure;

        double dx = targetWaterSurface.x - owner.getX();
        double dy = targetWaterSurface.y - owner.getEyeY();
        double dz = targetWaterSurface.z - owner.getZ();
        float yaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float pitch = (float) (-(Mth.atan2(dy, Math.max(0.25, horiz)) * (180.0 / Math.PI)));

        float sinYaw = Mth.sin(-yaw * (float) (Math.PI / 180.0) - (float) Math.PI);
        float cosYaw = Mth.cos(-yaw * (float) (Math.PI / 180.0) - (float) Math.PI);
        double startX = owner.getX() - (double) sinYaw * 0.3;
        double startY = owner.getEyeY();
        double startZ = owner.getZ() - (double) cosYaw * 0.3;
        this.moveTo(startX, startY, startZ, yaw, pitch);

        // Compute an accurate drag-compensated launch velocity (drag 0.92, gravity -0.03/tick) toward targetWaterSurface.
        Vec3 delta = targetWaterSurface.subtract(startX, startY, startZ);
        double dist = Math.max(0.5, delta.horizontalDistance());
        int flightTicks = Mth.clamp((int) Math.round(6.0 + dist * 2.2), 8, 28);
        double drag = 0.92;
        double geom = (1.0 - Math.pow(drag, flightTicks)) / (1.0 - drag);
        double vx = delta.x / geom;
        double vz = delta.z / geom;
        // Solve vertical displacement under drag + constant gravity -0.03/tick:
        // y(T) = v0 * geom - 0.03 * sum_{k=0..T-1} (1 - drag^(T-1-k)) / (1 - drag)
        double gravDrop = 0.0;
        double vyAcc = 0.0;
        for (int t = 0; t < flightTicks; t++) {
            vyAcc = (vyAcc - 0.03) * drag;
            gravDrop += vyAcc;
        }
        double vy = (delta.y - gravDrop) / geom;
        Vec3 launch = new Vec3(vx, Mth.clamp(vy, -0.35, 0.65), vz);
        this.setDeltaMovement(launch);
        this.setYRot((float) (Mth.atan2(launch.x, launch.z) * 180.0F / (float) Math.PI));
        this.setXRot((float) (Mth.atan2(launch.y, launch.horizontalDistance()) * 180.0F / (float) Math.PI));
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(DATA_BITING, false);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        if (DATA_BITING.equals(key)) {
            this.biting = this.getEntityData().get(DATA_BITING);
            if (this.biting) {
                this.setDeltaMovement(
                        this.getDeltaMovement().x,
                        (double) (-0.4F * Mth.nextFloat(this.syncRandom, 0.6F, 1.0F)),
                        this.getDeltaMovement().z);
            }
        }
        super.onSyncedDataUpdated(key);
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        return distance < 4096.0;
    }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) {
    }

    @Nullable
    public CivilianEntity getCivilianOwner() {
        Entity owner = this.getOwner();
        return owner instanceof CivilianEntity civ ? civ : null;
    }

    public boolean isBobbing() {
        return currentState == HookState.BOBBING;
    }

    public boolean isBiting() {
        return nibble > 0 || biting;
    }

    public int nibbleTicks() {
        return nibble;
    }

    public int timeUntilLured() {
        return timeUntilLured;
    }

    /** Test/debug hook to fast-forward the bobber directly to an active bite once bobbing in water. */
    public void triggerBiteForTest() {
        if (level() instanceof ServerLevel serverLevel) {
            currentState = HookState.BOBBING;
            timeUntilLured = 0;
            timeUntilHooked = 0;
            nibble = 30;
            biting = true;
            getEntityData().set(DATA_BITING, true);
            serverLevel.sendParticles(ParticleTypes.SPLASH, getX(), getY() + 0.5, getZ(), 6, 0.2, 0.0, 0.2, 0.2);
        }
    }

    @Override
    public void tick() {
        this.syncRandom.setSeed(this.getUUID().getLeastSignificantBits() ^ this.level().getGameTime());
        super.tick();
        CivilianEntity owner = getCivilianOwner();
        if (owner == null) {
            if (!level().isClientSide) {
                discard();
            }
            return;
        }
        if (!level().isClientSide && shouldStopFishing(owner)) {
            return;
        }

        BlockPos blockPos = this.blockPosition();
        FluidState fluidState = this.level().getFluidState(blockPos);
        float fluidHeight = fluidState.is(FluidTags.WATER) ? fluidState.getHeight(this.level(), blockPos) : 0.0F;
        boolean inWater = fluidHeight > 0.0F;

        if (!inWater && (this.onGround() || this.horizontalCollision)) {
            dryLandTicks++;
            if (!level().isClientSide && dryLandTicks >= MAX_DRY_LAND_TICKS) {
                discard();
                return;
            }
        } else {
            dryLandTicks = 0;
        }

        if (this.currentState == HookState.FLYING) {
            if (inWater) {
                this.setDeltaMovement(this.getDeltaMovement().multiply(0.3, 0.2, 0.3));
                this.currentState = HookState.BOBBING;
                return;
            }
            checkCollision();
        } else if (this.currentState == HookState.BOBBING) {
            Vec3 vel = this.getDeltaMovement();
            double dy = this.getY() + vel.y - (double) blockPos.getY() - (double) fluidHeight;
            if (Math.abs(dy) < 0.01) {
                dy += Math.signum(dy) * 0.1;
            }
            this.setDeltaMovement(vel.x * 0.9, vel.y - dy * (double) this.random.nextFloat() * 0.2, vel.z * 0.9);

            if (inWater) {
                if (this.biting) {
                    this.setDeltaMovement(this.getDeltaMovement().add(
                            0.0,
                            -0.1 * (double) this.syncRandom.nextFloat() * (double) this.syncRandom.nextFloat(),
                            0.0));
                }
                if (!this.level().isClientSide) {
                    catchingFish(blockPos);
                }
            }
        }

        if (!fluidState.is(FluidTags.WATER)) {
            this.setDeltaMovement(this.getDeltaMovement().add(0.0, -0.03, 0.0));
        }

        this.move(MoverType.SELF, this.getDeltaMovement());
        this.updateRotation();
        if (this.currentState == HookState.FLYING && (this.onGround() || this.horizontalCollision)) {
            this.setDeltaMovement(Vec3.ZERO);
        }

        this.setDeltaMovement(this.getDeltaMovement().scale(0.92));
        this.reapplyPosition();
    }

    private boolean shouldStopFishing(CivilianEntity owner) {
        boolean holdingRod = FishingItems.isFishingRod(owner.getMainHandItem())
                || FishingItems.isFishingRod(owner.getOffhandItem());
        if (!owner.isRemoved() && owner.isAlive() && holdingRod && this.distanceToSqr(owner) <= MAX_OWNER_DIST_SQ) {
            return false;
        }
        discard();
        return true;
    }

    private void checkCollision() {
        HitResult hitResult = ProjectileUtil.getHitResultOnMoveVector(this, this::canHitEntity);
        if (hitResult.getType() == HitResult.Type.BLOCK) {
            onHitBlock((BlockHitResult) hitResult);
        }
    }

    @Override
    protected boolean canHitEntity(Entity target) {
        return false;
    }

    @Override
    protected void onHitBlock(BlockHitResult result) {
        super.onHitBlock(result);
        this.setDeltaMovement(this.getDeltaMovement().normalize().scale(result.distanceTo(this)));
    }

    /** Mirrors vanilla {@code FishingHook.catchingFish} with water-size and Angling skill rate scaling. */
    private void catchingFish(BlockPos pos) {
        ServerLevel serverLevel = (ServerLevel) this.level();
        int step = 1;
        BlockPos above = pos.above();
        if (this.random.nextFloat() < 0.25F && this.level().isRainingAt(above)) {
            step++;
        }

        if (this.nibble > 0) {
            this.nibble--;
            if (this.nibble <= 0) {
                this.timeUntilLured = 0;
                this.timeUntilHooked = 0;
                this.biting = false;
                this.getEntityData().set(DATA_BITING, false);
            }
        } else if (this.timeUntilHooked > 0) {
            this.timeUntilHooked -= step;
            if (this.timeUntilHooked > 0) {
                this.fishAngle = this.fishAngle + (float) this.random.triangle(0.0, 9.188);
                float rad = this.fishAngle * (float) (Math.PI / 180.0);
                float sin = Mth.sin(rad);
                float cos = Mth.cos(rad);
                double px = this.getX() + (double) (sin * (float) this.timeUntilHooked * 0.1F);
                double py = (double) ((float) Mth.floor(this.getY()) + 1.0F);
                double pz = this.getZ() + (double) (cos * (float) this.timeUntilHooked * 0.1F);
                BlockState state = serverLevel.getBlockState(BlockPos.containing(px, py - 1.0, pz));
                if (state.is(Blocks.WATER)) {
                    if (this.random.nextFloat() < 0.15F) {
                        serverLevel.sendParticles(ParticleTypes.BUBBLE, px, py - 0.1F, pz, 1, (double) sin, 0.1, (double) cos, 0.0);
                    }
                    float vx = sin * 0.04F;
                    float vz = cos * 0.04F;
                    serverLevel.sendParticles(ParticleTypes.FISHING, px, py, pz, 0, (double) vz, 0.01, (double) (-vx), 1.0);
                    serverLevel.sendParticles(ParticleTypes.FISHING, px, py, pz, 0, (double) (-vz), 0.01, (double) vx, 1.0);
                }
            } else {
                this.playSound(SoundEvents.FISHING_BOBBER_SPLASH, 0.25F, 1.0F + (this.random.nextFloat() - this.random.nextFloat()) * 0.4F);
                double splashY = this.getY() + 0.5;
                int count = (int) (1.0F + this.getBbWidth() * 20.0F);
                serverLevel.sendParticles(ParticleTypes.BUBBLE, this.getX(), splashY, this.getZ(),
                        count, (double) this.getBbWidth(), 0.0, (double) this.getBbWidth(), 0.2F);
                serverLevel.sendParticles(ParticleTypes.FISHING, this.getX(), splashY, this.getZ(),
                        count, (double) this.getBbWidth(), 0.0, (double) this.getBbWidth(), 0.2F);
                this.nibble = Mth.nextInt(this.random, 20, 40);
                this.biting = true;
                this.getEntityData().set(DATA_BITING, true);
            }
        } else if (this.timeUntilLured > 0) {
            this.timeUntilLured -= step;
            float splashChance = 0.15F;
            if (this.timeUntilLured < 20) {
                splashChance += (float) (20 - this.timeUntilLured) * 0.05F;
            } else if (this.timeUntilLured < 40) {
                splashChance += (float) (40 - this.timeUntilLured) * 0.02F;
            } else if (this.timeUntilLured < 60) {
                splashChance += (float) (60 - this.timeUntilLured) * 0.01F;
            }
            if (this.random.nextFloat() < splashChance) {
                float angle = Mth.nextFloat(this.random, 0.0F, 360.0F) * (float) (Math.PI / 180.0);
                float dist = Mth.nextFloat(this.random, 25.0F, 60.0F);
                double px = this.getX() + (double) (Mth.sin(angle) * dist) * 0.1;
                double py = (double) ((float) Mth.floor(this.getY()) + 1.0F);
                double pz = this.getZ() + (double) (Mth.cos(angle) * dist) * 0.1;
                BlockState state = serverLevel.getBlockState(BlockPos.containing(px, py - 1.0, pz));
                if (state.is(Blocks.WATER)) {
                    serverLevel.sendParticles(ParticleTypes.SPLASH, px, py, pz, 2 + this.random.nextInt(2), 0.1F, 0.0, 0.1F, 0.0);
                }
            }
            if (this.timeUntilLured <= 0) {
                this.fishAngle = Mth.nextFloat(this.random, 0.0F, 360.0F);
                this.timeUntilHooked = Mth.nextInt(this.random, 20, 80);
            }
        } else {
            int rawVanilla = Mth.nextInt(this.random, FisherUtility.VANILLA_LURE_MIN_TICKS, FisherUtility.VANILLA_LURE_MAX_TICKS);
            double skillSpeed = CivilianSkills.speedMultiplier(skillLevel);
            this.timeUntilLured = FisherUtility.scaledLureTicks(
                    rawVanilla, lureReductionTicks, waterBlocks, fineWorkSpeed, productivity, skillSpeed);
        }
    }

    /**
     * Reels the line in through the vanilla {@link LootContextParamSets#FISHING} loot pipeline with Angling skill-gated
     * junk/treasure/fish odds and rookie fumble outcomes (missed bite or escaped flopping fish entity).
     */
    public RetrieveResult retrieve(ItemStack rod, boolean fumbled) {
        CivilianEntity owner = getCivilianOwner();
        if (this.level().isClientSide || owner == null) {
            discard();
            return RetrieveResult.NONE;
        }
        ServerLevel serverLevel = (ServerLevel) this.level();
        serverLevel.playSound(null, owner.getX(), owner.getY(), owner.getZ(),
                SoundEvents.FISHING_BOBBER_RETRIEVE, SoundSource.NEUTRAL,
                1.0F, 0.4F / (serverLevel.getRandom().nextFloat() * 0.4F + 0.8F));
        owner.gameEvent(GameEvent.ITEM_INTERACT_FINISH);

        if (this.nibble <= 0) {
            int dmg = this.onGround() ? 2 : 0;
            discard();
            return new RetrieveResult(RetrieveOutcome.NONE, null, List.of(), null, dmg);
        }

        CatchCategory category = FisherUtility.rollCatchCategory(
                skillLevel, allowTreasure, luckBonus, this.random.nextDouble());
        ResourceKey<LootTable> tableKey = switch (category) {
            case JUNK -> BuiltInLootTables.FISHING_JUNK;
            case TREASURE -> BuiltInLootTables.FISHING_TREASURE;
            case FISH -> BuiltInLootTables.FISHING_FISH;
        };

        LootParams lootParams = new LootParams.Builder(serverLevel)
                .withParameter(LootContextParams.ORIGIN, this.position())
                .withParameter(LootContextParams.TOOL, rod)
                .withParameter(LootContextParams.THIS_ENTITY, this)
                .withParameter(LootContextParams.ATTACKING_ENTITY, owner)
                .withLuck((float) this.luckBonus)
                .create(LootContextParamSets.FISHING);
        LootTable lootTable = serverLevel.getServer().reloadableRegistries().getLootTable(tableKey);
        List<ItemStack> rolled = lootTable.getRandomItems(lootParams);

        if (fumbled) {
            ItemStack firstFishStack = null;
            for (ItemStack stack : rolled) {
                if (!stack.isEmpty() && FishingItems.canSpawnFishEntity(stack)) {
                    firstFishStack = stack;
                    break;
                }
            }
            FumbleOutcome fumbleOutcome = FisherUtility.pickFumbleOutcome(
                    firstFishStack != null, this.random.nextDouble());
            if (fumbleOutcome == FumbleOutcome.ESCAPED_FISH && firstFishStack != null) {
                Mob fish = FishingItems.createFishEntityForItem(serverLevel, firstFishStack);
                if (fish != null) {
                    fish.moveTo(this.getX(), this.getY() + 0.25, this.getZ(), this.random.nextFloat() * 360.0F, 0.0F);
                    double d0 = owner.getX() - this.getX();
                    double d1 = owner.getY() - this.getY();
                    double d2 = owner.getZ() - this.getZ();
                    double horiz = Math.sqrt(d0 * d0 + d2 * d2);
                    fish.setDeltaMovement(
                            d0 * 0.11,
                            d1 * 0.1 + Math.sqrt(Math.max(1.0, horiz)) * 0.10 + 0.18,
                            d2 * 0.11);
                    fish.setPersistenceRequired();
                    serverLevel.addFreshEntity(fish);
                    discard();
                    return new RetrieveResult(RetrieveOutcome.FUMBLE_ESCAPED_FISH, category, List.of(), fish, 1);
                }
            }
            discard();
            return new RetrieveResult(RetrieveOutcome.FUMBLE_MISSED, category, List.of(), null, 1);
        }

        List<ItemEntity> drops = new ArrayList<>(rolled.size());
        for (ItemStack stack : rolled) {
            if (stack.isEmpty()) {
                continue;
            }
            ItemEntity itemEntity = new ItemEntity(serverLevel, this.getX(), this.getY(), this.getZ(), stack);
            double d0 = owner.getX() - this.getX();
            double d1 = owner.getY() - this.getY();
            double d2 = owner.getZ() - this.getZ();
            itemEntity.setDeltaMovement(
                    d0 * 0.1,
                    d1 * 0.1 + Math.sqrt(Math.sqrt(d0 * d0 + d1 * d1 + d2 * d2)) * 0.08,
                    d2 * 0.1);
            serverLevel.addFreshEntity(itemEntity);
            drops.add(itemEntity);
        }

        int rodDamage = this.onGround() ? 2 : 1;
        discard();
        return new RetrieveResult(RetrieveOutcome.CAUGHT_ITEMS, category, drops, null, rodDamage);
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag compound) {
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag compound) {
    }

    @Override
    protected Entity.MovementEmission getMovementEmission() {
        return Entity.MovementEmission.NONE;
    }

    @Override
    public void remove(Entity.RemovalReason reason) {
        updateOwnerInfo(null);
        super.remove(reason);
    }

    @Override
    public void onClientRemoval() {
        updateOwnerInfo(null);
    }

    @Override
    public void setOwner(@Nullable Entity owner) {
        super.setOwner(owner);
        updateOwnerInfo(this);
    }

    private void updateOwnerInfo(@Nullable CivilianFishingHook hook) {
        CivilianEntity civ = getCivilianOwner();
        if (civ != null) {
            if (hook != null) {
                civ.setActiveFishingHook(hook);
            } else if (civ.activeFishingHook() == this) {
                civ.setActiveFishingHook(null);
            }
        }
    }

    @Override
    public boolean canUsePortal(boolean allowPassengers) {
        return false;
    }

    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket(ServerEntity serverEntity) {
        Entity owner = this.getOwner();
        return new ClientboundAddEntityPacket(this, serverEntity, owner == null ? this.getId() : owner.getId());
    }

    @Override
    public void recreateFromPacket(ClientboundAddEntityPacket packet) {
        super.recreateFromPacket(packet);
        Entity owner = this.level().getEntity(packet.getData());
        if (owner instanceof CivilianEntity) {
            this.setOwner(owner);
        } else {
            this.discard();
        }
    }
}
