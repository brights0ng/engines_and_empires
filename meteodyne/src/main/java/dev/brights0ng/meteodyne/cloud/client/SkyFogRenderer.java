package dev.brights0ng.meteodyne.cloud.client;

import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import dev.brights0ng.meteodyne.fog.client.FogEffects;
import net.minecraft.client.renderer.ShaderInstance;

/**
 * Fogs the sky by direction (fog overhaul, 2026-12-04, Bright: fogged clouds stopped abruptly against an unfogged
 * sky). One full-screen quad at the far plane, depth-tested so it lands only on the sky (and on terrain
 * {@link FoggedTerrainDepth} pushed back, which is fog colour already), blending the fog colour over it by what the
 * air's fog stops along each direction ({@code sky_fog.fsh}, the same sum as the clouds). Drawn after the fogged-terrain
 * depth and before the clouds, so the clouds (opaque, fogged themselves) and the see-through veils and wisps (faded by
 * the same fog) go over a sky already fogged. Not with a shader pack (it draws its own sky) or inside a cloud.
 *
 * <p>Cost per frame: one quad, no depth copy. Render thread.
 */
final class SkyFogRenderer {

    private static ShaderInstance shader;

    static void setShader(ShaderInstance s) {
        shader = s;
    }

    static void apply(Matrix4f modelView, Matrix4f projection, double cameraY) {
        if (shader == null || !FogEffects.exponential() || FogEffects.bands() == null) {
            return;
        }
        shader.safeGetUniform("InvViewProj").set(new Matrix4f(projection).mul(modelView).invert());
        float[] c = RenderSystem.getShaderFogColor();
        shader.safeGetUniform("FogColor").set(c[0], c[1], c[2], 1f);
        FogEffects.uploadAirFog(shader, cameraY);

        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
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
        RenderSystem.enableCull();
    }

    private SkyFogRenderer() {
    }
}
