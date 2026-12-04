package dev.brights0ng.meteodyne.fog.client;

import org.joml.Matrix4f;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.level.material.FogType;

/**
 * Ground fog over the drawn world by each pixel's depth ({@code ground_fog.fsh}; fog pass 2, Bright 2026-12-04: the
 * camera-only fog was all or nothing, and taking over the game's fog colour cut a seam into the ordinary distance
 * fog). One depth copy and one blended full-screen quad, after the translucent blocks and before the fog's sprites.
 * Off with a shader pack, under water or lava, and inside a cloud. Render thread.
 */
public final class GroundFogPass {

    private static ShaderInstance shader;
    private static TextureTarget copy;

    public static void setShader(ShaderInstance s) {
        shader = s;
    }

    public static void apply(ClientLevel level, Camera camera, Matrix4f modelView, Matrix4f projection) {
        double ext = FogEffects.groundExtinction();
        double[] g = FogEffects.ground();
        if (shader == null || !(ext > 0) || !FogEffects.exponential() || FogEffects.insideCloud() != null
                || camera.getFluidInCamera() != FogType.NONE
                || !net.minecraft.world.level.Level.OVERWORLD.equals(level.dimension())) {
            return;
        }
        RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        if (copy == null) {
            copy = new TextureTarget(main.width, main.height, true, Minecraft.ON_OSX);
        } else if (copy.width != main.width || copy.height != main.height) {
            copy.resize(main.width, main.height, Minecraft.ON_OSX);
        }
        if (main.isStencilEnabled() && !copy.isStencilEnabled()) {
            copy.enableStencil();
        }
        copy.copyDepthFrom(main);
        main.bindWrite(false);

        float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
        FogEffects.GroundLight light = FogEffects.groundLight(level, partial);
        shader.setSampler("DepthSampler", copy.getDepthTextureId());
        shader.safeGetUniform("InvViewProj").set(new Matrix4f(projection).mul(modelView).invert());
        shader.safeGetUniform("GroundBand").set((float) ext, -1.0e4f, (float) g[1], 0f);
        shader.safeGetUniform("CameraY").set((float) camera.getPosition().y);
        shader.safeGetUniform("FogPath").set(FogEffects.skyPath());
        shader.safeGetUniform("GroundColor").set(light.base()[0], light.base()[1], light.base()[2], 1f);
        shader.safeGetUniform("SunColor").set(light.warm()[0], light.warm()[1], light.warm()[2], light.glow());
        shader.safeGetUniform("SunDir").set(light.sun()[0], light.sun()[1], light.sun()[2]);

        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(() -> shader);
        BufferBuilder b = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        b.addVertex(-1, -1, 0);
        b.addVertex(1, -1, 0);
        b.addVertex(1, 1, 0);
        b.addVertex(-1, 1, 0);
        BufferUploader.drawWithShader(b.buildOrThrow());
        RenderSystem.disableBlend();
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.enableCull();
    }

    private GroundFogPass() {
    }
}
