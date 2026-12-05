package dev.brights0ng.meteodyne.fog.client;

import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;

import dev.brights0ng.meteodyne.Meteodyne;
import dev.brights0ng.meteodyne.fog.FogTuning;
import dev.brights0ng.meteodyne.fog.GroundFogVolume;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;

/**
 * Draws ground fog as nested voxel tiers ({@link GroundFogVolume}; Bright 2026-12-04, plan
 * {@code claude/ground-fog-shells-plan.md}). Client (render thread), except the meshing, which runs on one worker.
 *
 * <h2>Modes</h2> ({@link FogTuning#groundMode}, to compare in game)
 * <ul>
 *   <li><b>PATH</b>: every tier face is drawn into an offscreen float image, adding (leaving faces) or subtracting
 *       (entering faces) its extinction step times its distance, cut at the scene's depth: per pixel the optical depth
 *       through the fog, which a full-screen pass turns into {@code 1 - exp(-depth)} of the fog's colour. Inside the
 *       fog the entering face is behind the eye, so the path starts at the eye: inside and outside agree.</li>
 *   <li><b>MAX_TIER</b> (kept as an alternative, Bright 2026-12-04; plain shells were dropped): the same image's alpha keeps the densest tier a ray meets before the scene (and the one the
 *       eye is in); the fog is that tier's fixed strength.</li>
 * </ul>
 * Drawn after the translucent blocks; off with a shader pack, under water or lava, inside a cloud and outside the
 * Overworld.
 */
public final class GroundFogShells {

    /** The camera may wander this far from the region's centre before it is rebuilt around it, blocks. */
    static final double RECENTRE = 16;
    /** The least time between rebuilds, ticks. */
    static final int MIN_REBUILD_TICKS = 40;
    /** Chunks of ground worked out per tick, at most. */
    static final int CHUNKS_PER_TICK = 32;
    /** MAX_TIER: a tier's strength is the fog of this many blocks at its density. */
    static final double MAX_TIER_PATH = 24;
    /** A build time long before any game time. */
    private static final long NEVER = Long.MIN_VALUE / 4;

    private static ShaderInstance shellShader;
    private static ShaderInstance compositeShader;

    private static final GroundHeights GROUND = new GroundHeights();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Meteodyne ground fog");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** What a mesh was built from. */
    private record Built(GroundFogVolume.Shape shape, int originX, int originZ, int voxel, double depth, int tiers,
                         double noise, MeshData mesh, ByteBufferBuilder memory, int quads, double[] ground,
                         GroundFogVolume.Basin basin) {
    }

    private static CompletableFuture<Built> pending;
    /** The drawn mesh and what it was built from (its mesh already uploaded and closed). */
    private static Built live;
    private static VertexBuffer buffer;
    /** When the last rebuild started (far in the past at first; MIN_VALUE would overflow {@code now - it}). */
    private static long lastBuildTick = NEVER;
    private static double centreX = Double.NaN, centreZ = Double.NaN;
    /** Ground newly worked out in the region since the last rebuild started. */
    private static boolean groundChanged;

    private static TextureTarget depthCopy;
    private static int accumFbo = -1;
    private static int accumTex = -1;
    private static int accumW, accumH;
    /** The driver refused the float image: ground fog stays off. */
    private static boolean accumRefused;

    public static void setShellShader(ShaderInstance s) {
        shellShader = s;
    }

    public static void setCompositeShader(ShaderInstance s) {
        compositeShader = s;
    }

    /** A chunk (re)loaded: its ground is worked out again. */
    public static void chunkLoaded(int cx, int cz) {
        GROUND.forget(cx, cz);
    }

    // ---- per tick: ground, rebuilds --------------------------------------------------------------------------------

    /** Once per client tick. */
    public static void tick(ClientLevel level, Vec3 camera) {
        collect();
        double[] fog = FogEffects.ground();
        if (!Level.OVERWORLD.equals(level.dimension()) || !(fog[0] > 0.01) || !(fog[1] > 0)) {
            return;
        }
        int voxel = FogTuning.groundVoxel;
        int radius = radius();
        long now = level.getGameTime();
        // The region: a square of whole chunks around the camera.
        int cx0 = (int) Math.floor((camera.x - radius) / 16), cx1 = (int) Math.floor((camera.x + radius) / 16);
        int cz0 = (int) Math.floor((camera.z - radius) / 16), cz1 = (int) Math.floor((camera.z + radius) / 16);
        int budget = CHUNKS_PER_TICK;
        for (int cz = cz0; cz <= cz1 && budget > 0; cz++) {
            for (int cx = cx0; cx <= cx1 && budget > 0; cx++) {
                if (!GROUND.fresh(cx, cz, now)) {
                    if (GROUND.compute(level, cx, cz, now)) {
                        groundChanged = true;
                    }
                    budget--;
                }
            }
        }
        if (now % 200 == 0) {
            GROUND.keepOnly(cx0, cz0, cx1, cz1);
        }
        if (pending != null || now - lastBuildTick < MIN_REBUILD_TICKS) {
            return;
        }
        double depth = fog[1];
        int tiers = FogTuning.groundTiers;
        double noise = FogTuning.groundNoise;
        boolean due = live == null || !Double.isFinite(centreX)
                || Math.hypot(camera.x - centreX, camera.z - centreZ) >= RECENTRE
                || Math.abs(depth - live.depth()) >= voxel / 2.0 || live.voxel() != voxel || live.tiers() != tiers
                || live.noise() != noise || groundChanged;
        if (!due) {
            return;
        }
        // Snapshot the ground under each voxel column (its lowest block), then mesh on the worker.
        int originX = cx0 * 16, originZ = cz0 * 16;
        int per = 16 / voxel;
        int n = (cx1 - cx0 + 1) * per;
        double[] ground = new double[n * n];
        java.util.Arrays.fill(ground, Double.NaN);
        for (int cz = cz0; cz <= cz1; cz++) {
            for (int cx = cx0; cx <= cx1; cx++) {
                short[] h = GROUND.chunk(cx, cz);
                if (h == null) {
                    continue;
                }
                for (int vj = 0; vj < per; vj++) {
                    for (int vi = 0; vi < per; vi++) {
                        int low = Integer.MAX_VALUE;
                        for (int dz = 0; dz < voxel && low != Integer.MIN_VALUE; dz++) {
                            for (int dx = 0; dx < voxel; dx++) {
                                short g = h[(vj * voxel + dz) * 16 + vi * voxel + dx];
                                if (g == Short.MIN_VALUE) {
                                    low = Integer.MIN_VALUE;
                                    break;
                                }
                                low = Math.min(low, g);
                            }
                        }
                        if (low != Integer.MIN_VALUE) {
                            ground[((cz - cz0) * per + vj) * n + (cx - cx0) * per + vi] = low;
                        }
                    }
                }
            }
        }
        groundChanged = false;
        lastBuildTick = now;
        centreX = camera.x;
        centreZ = camera.z;
        pending = CompletableFuture.supplyAsync(() -> build(ground, n, originX, originZ, voxel, depth, tiers, noise),
                WORKER);
    }

    /** How far around the camera, blocks: the setting, no further than the render distance. */
    private static int radius() {
        int view = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16;
        return Math.max(32, Math.min(FogTuning.groundRadius, view));
    }

    private static Built build(double[] ground, int n, int originX, int originZ, int voxel, double depth, int tiers,
                               double noise) {
        // Each column's top over its own terrain: the local basin floor plus the depth, by how hollow it lies.
        GroundFogVolume.Basin basin = GroundFogVolume.basin(ground, n, voxel, depth);
        GroundFogVolume.Shape shape = GroundFogVolume.shape(ground, n, originX, originZ, voxel, basin.top(), tiers,
                noise);
        if (!shape.any()) {
            return new Built(shape, originX, originZ, voxel, depth, tiers, noise, null, null, 0, ground, basin);
        }
        ByteBufferBuilder memory = new ByteBufferBuilder(1 << 20);
        BufferBuilder b = new BufferBuilder(memory, VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int quads = GroundFogVolume.mesh(shape, (x, y, z, tier) -> b.addVertex(x, y, z).setColor(tier, 0, 0, 255));
        MeshData mesh = b.build();
        if (mesh == null) {
            memory.close();
            return new Built(shape, originX, originZ, voxel, depth, tiers, noise, null, null, 0, ground, basin);
        }
        return new Built(shape, originX, originZ, voxel, depth, tiers, noise, mesh, memory, quads, ground, basin);
    }

    /** Uploads a finished build. */
    private static void collect() {
        if (pending == null || !pending.isDone()) {
            return;
        }
        Built b;
        try {
            b = pending.join();
        } catch (RuntimeException e) {
            Meteodyne.LOGGER.warn("Ground fog: meshing failed", e);
            pending = null;
            return;
        }
        pending = null;
        if (b.mesh() == null) {
            live = b;
            return;
        }
        if (buffer == null) {
            buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
        }
        buffer.bind();
        buffer.upload(b.mesh()); // closes the mesh
        VertexBuffer.unbind();
        b.memory().close();
        live = b;
    }

    /** Forgets everything (leaving a world). */
    public static void clear() {
        GROUND.clear();
        if (pending != null) {
            CompletableFuture<Built> p = pending;
            pending = null;
            p.thenAccept(b -> {
                if (b.memory() != null) {
                    RenderSystem.recordRenderCall(() -> {
                        b.mesh().close();
                        b.memory().close();
                    });
                }
            });
        }
        live = null;
        if (buffer != null) {
            buffer.close();
            buffer = null;
        }
        centreX = centreZ = Double.NaN;
        lastBuildTick = NEVER;
    }

    // ---- per frame ------------------------------------------------------------------------------------------------

    /** Draws the fog; after the translucent blocks. */
    public static void render(ClientLevel level, Camera camera, Matrix4f modelView, Matrix4f projection) {
        double beta = FogEffects.groundExtinction() * FogTuning.groundStrength;
        Built b = live;
        if (shellShader == null || compositeShader == null || buffer == null || b == null || b.mesh() == null
                || accumRefused
                || !(beta > 0) || !FogEffects.exponential() || FogEffects.insideCloud() != null
                || camera.getFluidInCamera() != FogType.NONE || !Level.OVERWORLD.equals(level.dimension())) {
            return;
        }
        Vec3 cam = camera.getPosition();
        int tiers = b.tiers();
        float[] step = new float[4];
        float[] strength = new float[4];
        FogTuning.GroundMode mode = FogTuning.groundMode;
        for (int k = 0; k < tiers && k < 4; k++) {
            step[k] = (float) (beta / tiers);
            // MAX_TIER: tier k is the fog of MAX_TIER_PATH blocks at its density.
            strength[k] = (float) (1 - Math.exp(-beta * (k + 1) / tiers * MAX_TIER_PATH));
        }
        float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
        float[] colour = FogEffects.groundColour(level, partial);
        Matrix4f invViewProj = new Matrix4f(projection).mul(modelView).invert();
        RenderTarget main = Minecraft.getInstance().getMainRenderTarget();

        shellShader.safeGetUniform("RegionOffset").set((float) (b.originX() - cam.x), (float) -cam.y,
                (float) (b.originZ() - cam.z));
        shellShader.safeGetUniform("InvViewProj").set(invViewProj);
        shellShader.safeGetUniform("TierStep").set(step[0], step[1], step[2], step[3]);
        shellShader.safeGetUniform("TierStrength").set(strength[0], strength[1], strength[2], strength[3]);

        // 1. The scene's depth, to read while the fog's faces are summed.
        if (depthCopy == null) {
            depthCopy = new TextureTarget(main.width, main.height, true, Minecraft.ON_OSX);
        } else if (depthCopy.width != main.width || depthCopy.height != main.height) {
            depthCopy.resize(main.width, main.height, Minecraft.ON_OSX);
        }
        if (main.isStencilEnabled() && !depthCopy.isStencilEnabled()) {
            depthCopy.enableStencil();
        }
        depthCopy.copyDepthFrom(main);
        shellShader.setSampler("DepthSampler", depthCopy.getDepthTextureId());

        // 2. Sum the faces into the float image: red adds (optical depth), alpha keeps the most (densest tier met).
        if (!bindAccum(main.width, main.height)) {
            main.bindWrite(true);
            return;
        }
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE);
        GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_MAX);
        drawMesh(modelView, projection);
        GL14.glBlendEquation(GL14.GL_FUNC_ADD);
        RenderSystem.defaultBlendFunc();

        // 3. The fog over the scene.
        main.bindWrite(true);
        int[] at = eyeVoxel(b, cam);
        float eyeStrength = 0;
        for (int k = tiers - 1; k >= 0; k--) {
            if (b.shape().inside(k, at[0], at[1], at[2])) {
                eyeStrength = k < 4 ? strength[k] : 0;
                break;
            }
        }
        compositeShader.setSampler("AccumSampler", accumTex);
        compositeShader.safeGetUniform("Mode").set(mode.ordinal());
        compositeShader.safeGetUniform("EyeStrength").set(eyeStrength);
        compositeShader.safeGetUniform("GroundColor").set(colour[0], colour[1], colour[2], 1f);
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(() -> compositeShader);
        BufferBuilder q = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        q.addVertex(-1, -1, 0);
        q.addVertex(1, -1, 0);
        q.addVertex(1, 1, 0);
        q.addVertex(-1, 1, 0);
        BufferUploader.drawWithShader(q.buildOrThrow());
        RenderSystem.disableBlend();
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.enableCull();
    }

    /** The voxel holding the eye, in the build's region. */
    private static int[] eyeVoxel(Built b, Vec3 cam) {
        int v = b.voxel();
        return new int[]{(int) Math.floor((cam.x - b.originX()) / v), (int) Math.floor(cam.y / v),
                (int) Math.floor((cam.z - b.originZ()) / v)};
    }

    private static void drawMesh(Matrix4f modelView, Matrix4f projection) {
        shellShader.setDefaultUniforms(VertexFormat.Mode.QUADS, modelView, projection,
                Minecraft.getInstance().getWindow());
        shellShader.apply();
        buffer.bind();
        buffer.draw();
        VertexBuffer.unbind();
        shellShader.clear();
    }

    /** Binds the float image (made or resized as needed) and clears it; false if the driver refused it. */
    private static boolean bindAccum(int w, int h) {
        if (accumFbo < 0) {
            accumFbo = GlStateManager.glGenFramebuffers();
            accumTex = TextureUtil.generateTextureId();
            accumW = accumH = -1;
        }
        if (w != accumW || h != accumH) {
            GlStateManager._bindTexture(accumTex);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL30.GL_CLAMP_TO_EDGE);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL30.GL_CLAMP_TO_EDGE);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, w, h, 0, GL11.GL_RGBA, GL11.GL_FLOAT,
                    (ByteBuffer) null);
            GlStateManager._bindTexture(0);
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, accumFbo);
            GlStateManager._glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D,
                    accumTex, 0);
            int status = GlStateManager.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                Meteodyne.LOGGER.warn("Ground fog: the float image is not supported here (status {}); ground fog off",
                        status);
                GlStateManager._glDeleteFramebuffers(accumFbo);
                TextureUtil.releaseTextureId(accumTex);
                accumFbo = accumTex = -1;
                accumRefused = true;
                return false;
            }
            accumW = w;
            accumH = h;
        }
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, accumFbo);
        GlStateManager._viewport(0, 0, w, h);
        RenderSystem.clearColor(0, 0, 0, 0);
        RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT, Minecraft.ON_OSX);
        return true;
    }

    /** {@code /meteodyne fog info}-style numbers: quads drawn, the region's side and voxel. */
    public static String describe() {
        Built b = live;
        if (b == null) {
            return "Ground fog shells: nothing built.";
        }
        String s = String.format("Ground fog shells: %d quads, %d x %d columns of %d blocks, up to %.1f blocks over "
                        + "each basin floor, %d tiers, mode %s.",
                b.quads(), b.shape().n(), b.shape().n(), b.voxel(), b.depth(), b.tiers(), FogTuning.groundMode);
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        int n = b.shape().n();
        int i = (int) Math.floor((cam.x - b.originX()) / b.voxel());
        int j = (int) Math.floor((cam.z - b.originZ()) / b.voxel());
        if (i < 0 || j < 0 || i >= n || j >= n) {
            return s + " The camera is outside the built region.";
        }
        int c = j * n + i;
        double lowest = Double.POSITIVE_INFINITY, highest = Double.NEGATIVE_INFINITY;
        for (double g : b.ground()) {
            if (Double.isFinite(g)) {
                lowest = Math.min(lowest, g);
                highest = Math.max(highest, g);
            }
        }
        return s + String.format(" Here: ground y %.0f, basin floor y %.1f, hollow %.0f%%, fog top y %.1f (%d fog "
                        + "voxels). Region ground y %.0f to %.0f.", b.ground()[c], b.basin().floor()[c],
                100 * b.basin().pool()[c], b.basin().top()[c],
                Math.max(0, b.shape().tops()[0][c] - b.shape().bottom()[c]), lowest, highest);
    }

    private GroundFogShells() {
    }
}
