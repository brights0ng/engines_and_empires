package dev.brights0ng.meteodyne.fog.client;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;

import dev.brights0ng.meteodyne.cloud.client.CloudWispRenderer;
import dev.brights0ng.meteodyne.fog.GroundFogPuffs;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * Draws ground fog's sprites ({@link GroundFogPuffs}; fog pass 2): soft haze billboards facing the camera, in the fog's
 * colour, sorted far to near. They give the fog a body seen from outside it (a valley's fog from the hill above, which
 * the camera-only terrain fog can't show) and some texture inside it; the thin layer ({@link FogEffects#bands}) does
 * the distance. Faded near the camera (no sprite fills the screen) and toward the edge of their reach; not dimmed by
 * the fog in front of them, which is their own colour. Client (render thread).
 */
public final class GroundFogRenderer {

    /** Puffs closer than this fade out, blocks. */
    static final double NEAR = 4;
    static final double NEAR_FADE = 10;

    private static VertexBuffer buffer;
    /** Ground heights by column, refreshed every {@value #HEIGHT_TICKS} ticks. */
    private static final Map<Long, Double> HEIGHTS = new HashMap<>();
    private static long heightsTick = Long.MIN_VALUE;
    static final int HEIGHT_TICKS = 40;

    /** Draws the puffs (after the translucent blocks), at {@code time} (partial ticks included). */
    public static void render(ClientLevel level, Matrix4f modelView, Matrix4f projection, Vec3 camera, double time) {
        double[] fog = FogEffects.ground();
        if (!FogEffects.enabled() || FogEffects.insideCloud() != null || !(fog[0] > 0.01)
                || !net.minecraft.world.level.Level.OVERWORLD.equals(level.dimension())) {
            return;
        }
        long tick = level.getGameTime();
        if (tick - heightsTick >= HEIGHT_TICKS || tick < heightsTick || HEIGHTS.size() > 20_000) {
            HEIGHTS.clear();
            heightsTick = tick;
        }
        List<GroundFogPuffs.Puff> puffs = GroundFogPuffs.around(camera.x, camera.z, time, fog[0], fog[1],
                (x, z) -> HEIGHTS.computeIfAbsent(((long) x << 32) ^ (z & 0xFFFFFFFFL), key -> {
                    if (!level.hasChunk(x >> 4, z >> 4)) {
                        return Double.NaN;
                    }
                    return (double) level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                }));
        if (puffs.isEmpty()) {
            return;
        }
        ResourceLocation texture = CloudWispRenderer.texture();
        ShaderInstance shader = GameRenderer.getPositionTexColorShader();
        if (texture == null || shader == null) {
            return;
        }
        record Drawn(double x, double y, double z, double d2, GroundFogPuffs.Puff p) {
        }
        java.util.ArrayList<Drawn> drawn = new java.util.ArrayList<>(puffs.size());
        for (GroundFogPuffs.Puff p : puffs) {
            double x = p.x() - camera.x, y = p.y() - camera.y, z = p.z() - camera.z;
            drawn.add(new Drawn(x, y, z, x * x + y * y + z * z, p));
        }
        drawn.sort((a, b) -> Double.compare(b.d2, a.d2));

        Camera cam = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vector3f left = cam.getLeftVector();
        Vector3f up = cam.getUpVector();
        float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
        FogEffects.GroundLight light = FogEffects.groundLight(level, partial);
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS,
                DefaultVertexFormat.POSITION_TEX_COLOR);
        int count = 0;
        for (Drawn d : drawn) {
            GroundFogPuffs.Puff p = d.p;
            double dist = Math.sqrt(d.d2);
            double alpha = p.alpha() * smooth((dist - NEAR) / NEAR_FADE)
                    * (1 - smooth((dist - 0.7 * GroundFogPuffs.RADIUS) / (0.3 * GroundFogPuffs.RADIUS)));
            if (alpha <= 0.004) {
                continue;
            }
            double c = Math.cos(p.turn()), s = Math.sin(p.turn()), size = p.size();
            double ux = (left.x() * c + up.x() * s) * size, uy = (left.y() * c + up.y() * s) * size,
                    uz = (left.z() * c + up.z() * s) * size;
            double vx = (-left.x() * s + up.x() * c) * size, vy = (-left.y() * s + up.y() * c) * size,
                    vz = (-left.z() * s + up.z() * c) * size;
            float a = (float) Math.min(1, alpha);
            // Ground fog's own colour along this line of sight (warm only toward a low sun), not the sky's.
            float[] col = FogEffects.groundColour(light, d.x, d.y, d.z);
            float r = col[0], g = col[1], b = col[2];
            vertex(bb, d.x - ux - vx, d.y - uy - vy, d.z - uz - vz, 0f, 1f, r, g, b, a);
            vertex(bb, d.x + ux - vx, d.y + uy - vy, d.z + uz - vz, 0.5f, 1f, r, g, b, a);
            vertex(bb, d.x + ux + vx, d.y + uy + vy, d.z + uz + vz, 0.5f, 0f, r, g, b, a);
            vertex(bb, d.x - ux + vx, d.y - uy + vy, d.z - uz + vz, 0f, 0f, r, g, b, a);
            count++;
        }
        MeshData mesh = bb.build();
        if (mesh == null) {
            return;
        }
        if (count == 0) {
            mesh.close();
            return;
        }
        if (buffer == null) {
            buffer = new VertexBuffer(VertexBuffer.Usage.DYNAMIC);
        }
        RenderSystem.setShaderTexture(0, texture);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        buffer.bind();
        buffer.upload(mesh);
        buffer.drawWithShader(modelView, projection, shader);
        VertexBuffer.unbind();
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
    }

    private static void vertex(BufferBuilder bb, double x, double y, double z, float u, float v, float r, float g,
                               float b, float a) {
        bb.addVertex((float) x, (float) y, (float) z).setUv(u, v).setColor(r, g, b, a);
    }

    private static double smooth(double t) {
        double c = t < 0 ? 0 : Math.min(1, t);
        return c * c * (3 - 2 * c);
    }

    /** Forgets cached heights (leaving a world). */
    public static void clear() {
        HEIGHTS.clear();
        heightsTick = Long.MIN_VALUE;
    }

    private GroundFogRenderer() {
    }
}
