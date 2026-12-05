package dev.brights0ng.meteodyne.cloud.client;

import java.io.IOException;

import org.joml.Matrix4f;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;

import dev.brights0ng.meteodyne.Meteodyne;
import dev.brights0ng.meteodyne.cloud.CloudScale;
import dev.brights0ng.meteodyne.compat.iris.IrisCompat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * Draws the voxel clouds: one opaque pass into the main framebuffer, right after solid terrain, so terrain and clouds
 * hide each other correctly and water draws over them.
 *
 * <p>Each cloud's mesh is drawn at PA's latest centre moved along its velocity to this frame, so clouds glide smoothly
 * between PA's once-a-second updates. Clouds outside the view, or past the draw distance, are skipped.
 *
 * <p>Vanilla's far clip plane is only 4x the render distance (768 blocks at 12 chunks), so while the renderer is on the
 * game's projection reaches out to the cloud draw distance instead (see {@code GameRendererCloudDepthMixin}). Depth
 * precision is set almost entirely by the near plane, so terrain doesn't lose any.
 *
 * <p>With an Iris shader pack on (2026-10-12), everything is drawn later instead, right after the translucent blocks
 * (where vanilla clouds go, give or take): by then the pack's deferred passes have run, so its ambient occlusion and
 * terrain fog never see the clouds (with them drawn after solid blocks, Complementary darkened every inner corner and
 * fogged them as terrain). The fogged-terrain depth trick is left out then: the pack draws its own fog. See
 * {@link IrisCompat} for how our shaders get past Iris.
 */
public final class CloudRenderer {

    private static ShaderInstance shader;

    /**
     * Whether the voxel clouds replace vanilla's in this level: on, and the Overworld (where the pack's weather lives).
     * Until the weather simulation produces clouds (phase 4 of {@code claude/weather-backbone-plan.md}) the sky is empty.
     */
    public static boolean active(ClientLevel level) {
        return level != null && CloudConfig.enabled() && Level.OVERWORLD.equals(level.dimension());
    }

    /** How far the projection must reach while the clouds are drawn: the draw distance out, and the tallest top up. */
    public static float depthFar() {
        double out = CloudConfig.drawDistance() * 1.2 + 512;
        double up = CloudScale.MAX_TOP_Y + 512;
        return (float) Math.sqrt(out * out + up * up);
    }

    public static void registerShaders(RegisterShadersEvent event) {
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    Meteodyne.id("clouds"),
                    CloudMeshes.FORMAT), s -> shader = s);
        } catch (IOException e) {
            Meteodyne.LOGGER.error("Clouds: couldn't load the cloud shader", e);
        }
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    Meteodyne.id("fog_depth"),
                    DefaultVertexFormat.POSITION), FoggedTerrainDepth::setShader);
        } catch (IOException e) {
            Meteodyne.LOGGER.error("Clouds: couldn't load the fogged-terrain depth shader", e);
        }
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    Meteodyne.id("cloud_veil"),
                    DefaultVertexFormat.POSITION_COLOR), CloudVeilRenderer::setShader);
        } catch (IOException e) {
            Meteodyne.LOGGER.error("Clouds: couldn't load the high-cloud veil shader", e);
        }
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    Meteodyne.id("sky_fog"),
                    DefaultVertexFormat.POSITION), SkyFogRenderer::setShader);
        } catch (IOException e) {
            Meteodyne.LOGGER.error("Fog: couldn't load the sky fog shader", e);
        }
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    Meteodyne.id("ground_fog_shell"),
                    DefaultVertexFormat.POSITION_COLOR), dev.brights0ng.meteodyne.fog.client.GroundFogShells::setShellShader);
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    Meteodyne.id("ground_fog_composite"),
                    DefaultVertexFormat.POSITION), dev.brights0ng.meteodyne.fog.client.GroundFogShells::setCompositeShader);
        } catch (IOException e) {
            Meteodyne.LOGGER.error("Fog: couldn't load the ground fog shaders", e);
        }
    }

    public static void onRenderStage(RenderLevelStageEvent event) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        double time = level.getGameTime() + partial;
        Vec3 camera = event.getCamera().getPosition();
        boolean shaders = IrisCompat.packInUse();
        // In water, lava, powder snow, blind or in darkness the game's fog has the camera (2026-12-05).
        boolean gameFog = dev.brights0ng.meteodyne.fog.client.FogEffects.gameFog(event.getCamera());
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SOLID_BLOCKS) {
            if (active(level) && !shaders) {
                if (!gameFog) {
                    // Terrain the fog has fully hidden mustn't hide the clouds behind it. Not under the game's fog:
                    // water's and lava's end so near that this cleared nearly all terrain and the clouds showed
                    // through the ground.
                    FoggedTerrainDepth.apply(event.getModelViewMatrix(), event.getProjectionMatrix());
                    // The sky fogged by direction, under the clouds (fog overhaul, 2026-12-04).
                    SkyFogRenderer.apply(event.getModelViewMatrix(), event.getProjectionMatrix(), camera.y);
                }
                drawAll(level, event, camera, time, partial, gameFog);
            }
        } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            if (active(level) && shaders) {
                drawAll(level, event, camera, time, partial, gameFog);
            }
            if (!shaders) {
                // Ground fog's voxel tiers (2026-12-04), over water and glass too.
                dev.brights0ng.meteodyne.fog.client.GroundFogShells.render(level, event.getCamera(),
                        event.getModelViewMatrix(), event.getProjectionMatrix());
            }
            CloudOutlines.render(camera, time);
        }
    }

    private static void drawAll(ClientLevel level, RenderLevelStageEvent event, Vec3 camera, double time,
                                float partial, boolean gameFog) {
        drawClouds(level, event.getModelViewMatrix(), event.getProjectionMatrix(), event.getFrustum(), camera, time,
                partial, gameFog);
        // The see-through high clouds, over the voxel clouds' depth. Far past any water or lava fog: not drawn then.
        if (!gameFog) {
            CloudVeilRenderer.render(event.getModelViewMatrix(), event.getProjectionMatrix(), camera, partial);
        }
    }

    private static void drawClouds(ClientLevel level, Matrix4f modelView, Matrix4f projection, Frustum frustum,
                                   Vec3 camera, double time, float partial, boolean gameFog) {
        if (shader == null) {
            return;
        }
        float drawDistance = CloudConfig.drawDistance();
        // The light's colours by the time of day (CloudColours), with a mild dimming in rain and thunder.
        double h = CloudColours.sunHeight(level.getTimeOfDay(partial));
        double dim = 1 - 0.15 * level.getRainLevel(partial) - 0.1 * level.getThunderLevel(partial);
        double[] sky = CloudColours.sky(h);
        double[] sun = CloudColours.sun(h);
        shader.safeGetUniform("SkyColor").set((float) (sky[0] * dim), (float) (sky[1] * dim), (float) (sky[2] * dim));
        shader.safeGetUniform("SunColor").set((float) (sun[0] * dim), (float) (sun[1] * dim), (float) (sun[2] * dim));
        if (gameFog || dev.brights0ng.meteodyne.fog.client.FogEffects.insideCloud() != null) {
            // Inside a cloud its faces (holes, the far wall) fade into the fog like everything else, in every
            // direction: the game's fog, which the in-cloud fog has just set. Likewise in water, lava and the like
            // (2026-12-05, Bright: fade with the game's fog, not hide), so a cloud past the water's fog is fog colour.
            shader.safeGetUniform("CloudFogStart").set(RenderSystem.getShaderFogStart());
            shader.safeGetUniform("CloudFogEnd").set(Math.max(RenderSystem.getShaderFogEnd(), 0.5f));
            shader.safeGetUniform("CloudFogSphere").set(1f);
        } else {
            shader.safeGetUniform("CloudFogStart").set(drawDistance * 0.45f);
            shader.safeGetUniform("CloudFogEnd").set(drawDistance);
            shader.safeGetUniform("CloudFogSphere").set(0f);
        }
        shader.safeGetUniform("Flash").set(0f);
        // The air's fog (rain, snow, haze) along each line of sight (fog overhaul, 2026-12-04).
        dev.brights0ng.meteodyne.fog.client.FogEffects.uploadAirFog(shader, camera.y);
        // Lightning's local glow (weather phase 6c); none under the game's fog (it is added past the fog).
        dev.brights0ng.meteodyne.lightning.client.ClientLightning.upload(shader, camera);
        if (gameFog) {
            for (String flash : new String[] {"FlashA", "FlashB", "FlashC", "FlashD"}) {
                shader.safeGetUniform(flash).set(0f, 0f, 0f, 0f);
            }
        }
        CloudLight light = CloudLight.at(level.getTimeOfDay(partial));
        shader.safeGetUniform("LightDir").set((float) light.x(), (float) light.y(), (float) light.z());
        shader.safeGetUniform("LightStrength").set((float) light.strength());
        shader.safeGetUniform("SilverStrength").set((float) CloudTuning.silverLining);
        shader.safeGetUniform("ShadowSide").set((float) CloudTuning.shadowSide);

        // One shader setup for all sections; per formation only the offset changes.
        Uniform offset = shader.getUniform("CloudOffset");
        if (offset == null) {
            return;
        }
        Uniform bias = shader.getUniform("DepthBias");
        // Cross-fades and dissolves (CloudMeshes, Dissolves): the noise range of fragments kept, and where the noise
        // pattern is (the frame's position, wrapped: the pattern repeats every NOISE_PERIOD blocks).
        Uniform dissolve = shader.getUniform("DissolveRange");
        Uniform noiseOrigin = shader.getUniform("NoiseOrigin");
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        // Back faces are drawn too: they're hidden behind the front faces anyway, and wherever the mesh leaves a
        // sub-pixel crack (T-junctions the seam overlap can't reach) they fill it with cloud instead of sky.
        RenderSystem.disableCull();
        shader.setDefaultUniforms(VertexFormat.Mode.QUADS, modelView, projection, Minecraft.getInstance().getWindow());
        shader.apply();
        IrisCompat.afterApply();
        for (CloudMeshes.Drawable d : CloudMeshes.drawables(time)) {
            double x = d.x();
            double z = d.z();
            boolean offsetSet = false;
            for (CloudMeshes.Section s : d.sections()) {
                CloudVoxelizer.Result r = s.result;
                AABB box = new AABB(x + r.minX(), r.minY(), z + r.minZ(), x + r.maxX(), r.maxY(), z + r.maxZ());
                if (!frustum.isVisible(box)) {
                    continue;
                }
                if (!offsetSet) {
                    offset.set((float) (x - camera.x), (float) -camera.y, (float) (z - camera.z));
                    offset.upload();
                    if (bias != null) {
                        // Two depth-buffer steps per layer (24-bit depth: 2^-23 in clip-space z per step).
                        bias.set((float) (d.depthLayer() * 2 * Math.scalb(1.0, -23)));
                        bias.upload();
                    }
                    if (dissolve != null && noiseOrigin != null) {
                        dissolve.set(d.dissolveLo(), d.dissolveHi());
                        dissolve.upload();
                        noiseOrigin.set(wrap(x), wrap(z));
                        noiseOrigin.upload();
                    }
                    offsetSet = true;
                }
                s.buffer.bind();
                s.buffer.draw();
            }
        }
        VertexBuffer.unbind();
        shader.clear();
        IrisCompat.afterClear();
        RenderSystem.enableCull();
    }

    /**
     * The sky's light on the clouds: vanilla's day-night curve for cloud colour, but with only a mild dimming in rain
     * and thunder. Vanilla greys clouds out heavily in bad weather, which on top of the storms' own darkness turned
     * their bases black; here a storm's darkness comes from the storm itself.
     */
    public static Vec3 tint(ClientLevel level, float partial) {
        float day = level.getTimeOfDay(partial);
        double light = Math.max(0, Math.min(1, Math.cos(day * Math.PI * 2) * 2 + 0.5));
        double dim = 1 - 0.15 * level.getRainLevel(partial) - 0.1 * level.getThunderLevel(partial);
        return new Vec3((light * 0.9 + 0.1) * dim, (light * 0.9 + 0.1) * dim, (light * 0.85 + 0.15) * dim);
    }

    /** The dissolve noise's period, blocks: a multiple of its cell sizes (clouds.fsh), small enough for floats. */
    static final int NOISE_PERIOD = 4096;

    /** {@code v} wrapped into [0, {@link #NOISE_PERIOD}). */
    static float wrap(double v) {
        double w = v - NOISE_PERIOD * Math.floor(v / NOISE_PERIOD);
        return (float) w;
    }

    private CloudRenderer() {
    }
}
