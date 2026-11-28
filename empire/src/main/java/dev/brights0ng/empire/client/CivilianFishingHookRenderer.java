// Written by Gemini.
package dev.brights0ng.empire.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.civilian.CivilianFishingHook;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.ItemAbilities;

/**
 * Renders {@link CivilianFishingHook} identically to vanilla's {@code FishingHookRenderer}: vanilla bobber billboard
 * texture ({@code textures/entity/fishing_hook.png}) and 16-segment parabolic {@code lineStrip} from the civilian's
 * held fishing rod tip to the bobber.
 */
public class CivilianFishingHookRenderer extends EntityRenderer<CivilianFishingHook> {

    private static final ResourceLocation TEXTURE_LOCATION =
            ResourceLocation.withDefaultNamespace("textures/entity/fishing_hook.png");
    private static final RenderType RENDER_TYPE = RenderType.entityCutout(TEXTURE_LOCATION);
    private static final float CIVILIAN_RENDER_SCALE = 0.9375F;

    public CivilianFishingHookRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    @Override
    public void render(CivilianFishingHook entity, float entityYaw, float partialTicks,
                       PoseStack poseStack, MultiBufferSource buffer, int packedLight) {
        CivilianEntity civ = entity.getCivilianOwner();
        if (civ == null) {
            return;
        }
        poseStack.pushPose();
        poseStack.pushPose();
        poseStack.scale(0.5F, 0.5F, 0.5F);
        poseStack.mulPose(this.entityRenderDispatcher.cameraOrientation());
        PoseStack.Pose bobberPose = poseStack.last();
        VertexConsumer bobberConsumer = buffer.getBuffer(RENDER_TYPE);
        vertex(bobberConsumer, bobberPose, packedLight, 0.0F, 0, 0, 1);
        vertex(bobberConsumer, bobberPose, packedLight, 1.0F, 0, 1, 1);
        vertex(bobberConsumer, bobberPose, packedLight, 1.0F, 1, 1, 0);
        vertex(bobberConsumer, bobberPose, packedLight, 0.0F, 1, 0, 0);
        poseStack.popPose();

        Vec3 handPos = getCivilianRodTipPos(civ, partialTicks);
        Vec3 bobberPos = entity.getPosition(partialTicks).add(0.0, 0.25, 0.0);
        float dx = (float) (handPos.x - bobberPos.x);
        float dy = (float) (handPos.y - bobberPos.y);
        float dz = (float) (handPos.z - bobberPos.z);

        VertexConsumer lineConsumer = buffer.getBuffer(RenderType.lineStrip());
        PoseStack.Pose linePose = poseStack.last();
        for (int j = 0; j <= 16; j++) {
            stringVertex(dx, dy, dz, lineConsumer, linePose, fraction(j, 16), fraction(j + 1, 16));
        }

        poseStack.popPose();
        super.render(entity, entityYaw, partialTicks, poseStack, buffer, packedLight);
    }

    private Vec3 getCivilianRodTipPos(CivilianEntity civ, float partialTick) {
        if (this.entityRenderDispatcher.getRenderer(civ) instanceof CivilianRenderer civilianRenderer) {
            return civilianRenderer.computeFishingRodTipWorldPos(civ, partialTick);
        }
        int armSign = civ.getMainArm() == HumanoidArm.RIGHT ? 1 : -1;
        ItemStack main = civ.getMainHandItem();
        if (!main.canPerformAction(ItemAbilities.FISHING_ROD_CAST)) {
            armSign = -armSign;
        }
        float bodyYawRad = Mth.lerp(partialTick, civ.yBodyRotO, civ.yBodyRot) * (float) (Math.PI / 180.0);
        double sin = Mth.sin(bodyYawRad);
        double cos = Mth.cos(bodyYawRad);
        float scale = civ.getScale() * CIVILIAN_RENDER_SCALE;
        double side = (double) armSign * 0.35 * (double) scale;
        double forward = 0.8 * (double) scale;
        float crouchOffset = civ.isCrouching() ? -0.1875F : 0.0F;
        return civ.getEyePosition(partialTick).add(
                -cos * side - sin * forward,
                (double) crouchOffset - 0.45 * (double) scale,
                -sin * side + cos * forward);
    }

    private static float fraction(int numerator, int denominator) {
        return (float) numerator / (float) denominator;
    }

    private static void vertex(VertexConsumer consumer, PoseStack.Pose pose, int packedLight,
                               float x, int y, int u, int v) {
        consumer.addVertex(pose, x - 0.5F, (float) y - 0.5F, 0.0F)
                .setColor(-1)
                .setUv((float) u, (float) v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(packedLight)
                .setNormal(pose, 0.0F, 1.0F, 0.0F);
    }

    private static void stringVertex(float x, float y, float z, VertexConsumer consumer, PoseStack.Pose pose,
                                     float t, float nextT) {
        float px = x * t;
        float py = y * (t * t + t) * 0.5F + 0.25F;
        float pz = z * t;
        float nx = x * nextT - px;
        float ny = y * (nextT * nextT + nextT) * 0.5F + 0.25F - py;
        float nz = z * nextT - pz;
        float len = Mth.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > 1e-6F) {
            nx /= len;
            ny /= len;
            nz /= len;
        }
        consumer.addVertex(pose, px, py, pz).setColor(-16777216).setNormal(pose, nx, ny, nz);
    }

    @Override
    public ResourceLocation getTextureLocation(CivilianFishingHook entity) {
        return TEXTURE_LOCATION;
    }
}
