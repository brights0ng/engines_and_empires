// Written by Claude; added vanilla held-food arm poses by ChatGPT; added rough-sleep ground lift and fishing-rod tip tracking by Gemini.
package dev.brights0ng.empire.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.civilian.CivilianSpeechStore;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.common.ItemAbilities;
import org.joml.Vector4f;

/** A civilian as a slim player (outer layer on) in its composed skin, with its speech bubble above its name. */
public class CivilianRenderer extends HumanoidMobRenderer<CivilianEntity, PlayerModel<CivilianEntity>> {

    // Tip pixel of vanilla textures/item/fishing_rod_cast.png in [0..1] item model space (row 1, col 14 of 16x16).
    private static final float ROD_TIP_MODEL_X = 14.0F / 16.0F;
    private static final float ROD_TIP_MODEL_Y = 14.5F / 16.0F;
    private static final float ROD_TIP_MODEL_Z = 0.5F;

    public CivilianRenderer(EntityRendererProvider.Context context) {
        super(context, new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER_SLIM), true), 0.5F);
        addLayer(new HumanoidArmorLayer<>(this,
                new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_SLIM_INNER_ARMOR)),
                new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_SLIM_OUTER_ARMOR)),
                context.getModelManager()));
    }

    @Override
    protected void scale(CivilianEntity civilian, PoseStack poseStack, float partialTick) {
        // Same as players.
        poseStack.scale(0.9375F, 0.9375F, 0.9375F);
    }

    @Override
    public ResourceLocation getTextureLocation(CivilianEntity civilian) {
        return CivilianSkinCache.get(civilian.appearance());
    }

    private void applyArmPoses(CivilianEntity civilian) {
        // Reset the shared model for each entity. PlayerRenderer's EAT/DRINK path falls through to ITEM.
        model.rightArmPose = HumanoidModel.ArmPose.EMPTY;
        model.leftArmPose = HumanoidModel.ArmPose.EMPTY;
        if (civilian.isUsingItem() && civilian.getUseItemRemainingTicks() > 0) {
            InteractionHand hand = civilian.getUsedItemHand();
            UseAnim animation = civilian.getItemInHand(hand).getUseAnimation();
            if (animation == UseAnim.EAT || animation == UseAnim.DRINK) {
                HumanoidArm arm = hand == InteractionHand.MAIN_HAND ? civilian.getMainArm() : civilian.getMainArm().getOpposite();
                if (arm == HumanoidArm.RIGHT) model.rightArmPose = HumanoidModel.ArmPose.ITEM;
                else model.leftArmPose = HumanoidModel.ArmPose.ITEM;
            }
        } else if (civilian.isFishingCast() || civilian.getMainHandItem().canPerformAction(ItemAbilities.FISHING_ROD_CAST)) {
            if (civilian.getMainArm() == HumanoidArm.RIGHT) model.rightArmPose = HumanoidModel.ArmPose.ITEM;
            else model.leftArmPose = HumanoidModel.ArmPose.ITEM;
        }
    }

    /**
     * Computes the exact world-space tip of {@code civilian}'s held fishing rod at {@code partialTick} by replaying the
     * exact {@link PlayerModel}, {@code ItemInHandLayer}, and item-model camera transform chain, so the rendered
     * fishing line bobs, swings, and turns in lockstep with the arm and rod.
     */
    public Vec3 computeFishingRodTipWorldPos(CivilianEntity civilian, float partialTick) {
        applyArmPoses(civilian);
        this.model.attackTime = this.getAttackAnim(civilian, partialTick);
        boolean shouldSit = civilian.isPassenger()
                && civilian.getVehicle() != null && civilian.getVehicle().shouldRiderSit();
        this.model.riding = shouldSit;
        this.model.young = civilian.isBaby();

        float yBodyRot = Mth.rotLerp(partialTick, civilian.yBodyRotO, civilian.yBodyRot);
        float yHeadRot = Mth.rotLerp(partialTick, civilian.yHeadRotO, civilian.yHeadRot);
        float netHeadYaw = yHeadRot - yBodyRot;
        if (shouldSit && civilian.getVehicle() instanceof LivingEntity vehicle) {
            yBodyRot = Mth.rotLerp(partialTick, vehicle.yBodyRotO, vehicle.yBodyRot);
            netHeadYaw = yHeadRot - yBodyRot;
            float clamped = Mth.clamp(Mth.wrapDegrees(netHeadYaw), -85.0F, 85.0F);
            yBodyRot = yHeadRot - clamped;
            if (clamped * clamped > 2500.0F) {
                yBodyRot += clamped * 0.2F;
            }
            netHeadYaw = yHeadRot - yBodyRot;
        }
        float headPitch = Mth.lerp(partialTick, civilian.xRotO, civilian.getXRot());
        if (isEntityUpsideDown(civilian)) {
            headPitch *= -1.0F;
            netHeadYaw *= -1.0F;
        }
        netHeadYaw = Mth.wrapDegrees(netHeadYaw);

        PoseStack pose = new PoseStack();
        float entityScale = civilian.getScale();
        pose.scale(entityScale, entityScale, entityScale);
        float ageInTicks = this.getBob(civilian, partialTick);
        this.setupRotations(civilian, pose, ageInTicks, yBodyRot, partialTick, entityScale);
        pose.scale(-1.0F, -1.0F, 1.0F);
        this.scale(civilian, pose, partialTick);
        pose.translate(0.0F, -1.501F, 0.0F);

        float limbSwingAmount = 0.0F;
        float limbSwing = 0.0F;
        if (!shouldSit && civilian.isAlive()) {
            limbSwingAmount = Math.min(1.0F, civilian.walkAnimation.speed(partialTick));
            limbSwing = civilian.walkAnimation.position(partialTick);
            if (civilian.isBaby()) {
                limbSwing *= 3.0F;
            }
        }
        this.model.prepareMobModel(civilian, limbSwing, limbSwingAmount, partialTick);
        this.model.setupAnim(civilian, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch);

        if (this.model.young) {
            pose.translate(0.0F, 0.75F, 0.0F);
            pose.scale(0.5F, 0.5F, 0.5F);
        }

        ItemStack main = civilian.getMainHandItem();
        boolean rodInMain = main.canPerformAction(ItemAbilities.FISHING_ROD_CAST)
                || !civilian.getOffhandItem().canPerformAction(ItemAbilities.FISHING_ROD_CAST);
        ItemStack rodStack = rodInMain ? main : civilian.getOffhandItem();
        if (rodStack.isEmpty()) {
            rodStack = new ItemStack(Items.FISHING_ROD);
        }
        HumanoidArm arm = rodInMain ? civilian.getMainArm() : civilian.getMainArm().getOpposite();
        boolean leftHand = arm == HumanoidArm.LEFT;

        this.model.translateToHand(arm, pose);
        pose.mulPose(Axis.XP.rotationDegrees(-90.0F));
        pose.mulPose(Axis.YP.rotationDegrees(180.0F));
        pose.translate((float) (leftHand ? -1 : 1) / 16.0F, 0.125F, -0.625F);

        ItemDisplayContext displayContext = leftHand
                ? ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
        BakedModel bakedModel = Minecraft.getInstance().getItemRenderer()
                .getModel(rodStack, civilian.level(), civilian, civilian.getId() + displayContext.ordinal());
        ClientHooks.handleCameraTransforms(pose, bakedModel, displayContext, leftHand);
        pose.translate(-0.5F, -0.5F, -0.5F);

        Vector4f tip = new Vector4f(ROD_TIP_MODEL_X, ROD_TIP_MODEL_Y, ROD_TIP_MODEL_Z, 1.0F);
        pose.last().pose().transform(tip);
        return civilian.getPosition(partialTick).add(tip.x(), tip.y(), tip.z());
    }

    @Override
    public void render(CivilianEntity civilian, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffer, int packedLight) {
        applyArmPoses(civilian);
        boolean roughLift = civilian.isRoughSleeping() && !civilian.isSleeping();
        if (roughLift) {
            poseStack.pushPose();
            poseStack.translate(0.0, 0.15, 0.0);
        }
        super.render(civilian, entityYaw, partialTick, poseStack, buffer, packedLight);
        if (roughLift) {
            poseStack.popPose();
        }
        CivilianSpeechStore.Bubble bubble = CivilianSpeechStore.get(civilian.getId());
        if (bubble != null) {
            CivilianBubbleRenderer.render(civilian, bubble, entityRenderDispatcher, getFont(), partialTick, poseStack,
                    buffer, packedLight);
        }
    }
}
