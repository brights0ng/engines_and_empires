package dev.brights0ng.meteodyne.fog.client;

import com.mojang.blaze3d.shaders.FogShape;
import org.joml.Vector3f;

import dev.brights0ng.meteodyne.cloud.CloudScale;
import dev.brights0ng.meteodyne.cloud.client.CloudConfig;
import dev.brights0ng.meteodyne.cloud.client.CloudInterior;
import dev.brights0ng.meteodyne.cloud.client.CloudRenderer;
import dev.brights0ng.meteodyne.compat.iris.IrisCompat;
import dev.brights0ng.meteodyne.fog.FogModel;
import dev.brights0ng.meteodyne.fog.FogTuning;
import dev.brights0ng.meteodyne.rain.LocalWeather;
import dev.brights0ng.meteodyne.rain.RainModel;
import dev.brights0ng.meteodyne.sky.client.ClientStorm;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * The pack's fog (Bright, 2026-10-04; storm rework 2026-10-09; overhaul 2026-12-04; visual only).
 *
 * <ul>
 *   <li><b>Inside a cloud</b> ({@link CloudInterior}): on the moment the camera enters a drawn cloud voxel, off the
 *       moment it leaves. Visibility by cloud type ({@link FogTuning#cloudVisibility}), as a sphere, in the cloud's own
 *       grey lit by the sky; the sky is hidden. Unchanged by the overhaul.</li>
 *   <li><b>The air's fog</b> (overhaul, 2026-12-04, Bright: realistic and gradual, replacing vanilla's abrupt fog):
 *       {@link FogModel} bands, for now one, from the ground to the base of the cloud overhead, holding the rain or
 *       snow falling on the camera and the storm's haze ({@link FogTuning#extinction}). Terrain and entities get
 *       exponential fog by the extinction at the camera ({@code fog.glsl}, vanilla's and Sodium's, told by a negative
 *       fog start), scaled by how open the camera is to the sky, with a soft fade at the render edge even in clear
 *       air. Clouds ({@link #bands}), the sky ({@code SkyFogRenderer}) and wisps fade by what gets through along their
 *       own line of sight, so a cloud overhead shows through light rain and not through heavy, and the sky fades with
 *       the clouds in front of it.</li>
 * </ul>
 *
 * <p>With an Iris shader pack the pack draws the terrain's fog: the fog values stay plain (linear, start 0), the sky
 * pass is off. Water, lava, blindness and darkness keep the game's own fog. The colour rules are unchanged: a dark
 * blue-grey in rain and storms, pale grey in snow, the sky turning to it by {@link #skyTint}.
 */
public final class FogEffects {

    /** The bottom of the air's band: below anything. */
    private static final double GROUND = -1.0e4;

    /** The rain or snow falling on the camera (strength 0-1), eased. */
    private static double rain;
    /** How far from rain to snow (0-1), eased. */
    private static double snow;
    /** How open the camera is to the sky (its sky light / 15), eased. */
    private static double exposure;
    /** The base of the cloud over the camera (the top of the rain band), eased. */
    private static double base = CloudScale.MIN_BASE_Y;
    /** Ground fog (fog pass 2, from the server): density 0-1 and top world y, eased. */
    private static double groundDensity;
    private static double groundTop = Double.NEGATIVE_INFINITY;
    /** Seconds over which ground fog eases toward each sync. */
    static final double GROUND_EASE_SECONDS = 15;
    /** Blocks below the ground fog's top over which the camera's fog fades in. */
    static final double GROUND_EDGE = 3;

    /** The cloud around the camera this frame, or null; and what the frame was. */
    private static CloudInterior.Inside inside;
    private static long frameTick = Long.MIN_VALUE;
    private static float framePartial = Float.NaN;
    private static Vec3 frameCamera = Vec3.ZERO;

    public static void init() {
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, ViewportEvent.ComputeFogColor.class,
                FogEffects::onFogColour);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, ViewportEvent.RenderFog.class,
                FogEffects::onRenderFog);
        NeoForge.EVENT_BUS.addListener(FogEffects::onClientTick);
    }

    /** Whether the pack's fog is in charge. */
    public static boolean enabled() {
        return FogTuning.enabled;
    }

    /** The cloud the camera is inside this frame, or null. */
    public static CloudInterior.Inside insideCloud() {
        return FogTuning.enabled ? inside : null;
    }

    /**
     * The air's fog bands now (outdoors or not: what is seen through a window is out there), or null when the pack's
     * fog is off, the camera is inside a cloud (the in-cloud fog does it) or there is no fog.
     */
    public static FogModel.Band[] bands() {
        if (!FogTuning.enabled || inside != null) {
            return null;
        }
        float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
        double ext = airExtinction(partial);
        double ground = groundExtinction();
        if (!(ext > 0) && !(ground > 0)) {
            return null;
        }
        return new FogModel.Band[] {ext > 0 ? new FogModel.Band(ext, GROUND, base) : FogModel.Band.NONE,
                ground > 0 ? new FogModel.Band(ground, GROUND, groundTop) : FogModel.Band.NONE};
    }

    /** Ground fog's extinction (the thin layer under its top), per block; 0 without it. */
    public static double groundExtinction() {
        if (!FogTuning.enabled || !(groundDensity > 0.01) || !Double.isFinite(groundTop)) {
            return 0;
        }
        return FogModel.extinctionFor(dev.brights0ng.meteodyne.cloud.sim.GroundFog.visibility(groundDensity));
    }

    /** Ground fog now: {density 0-1, top world y}. */
    public static double[] ground() {
        return new double[]{groundDensity, groundTop};
    }

    /** Ground fog's own colour: a near-white grey (Bright, 2026-12-04: whiter, not the sky's colour). */
    static final double[] GROUND_COLOUR = {0.86, 0.87, 0.89};
    /** What low sunlight through it turns it to, looking toward the sun. */
    static final double[] GROUND_SUNLIT = {1.0, 0.78, 0.5};

    /**
     * Ground fog's colour seen along direction ({@code dx}, {@code dy}, {@code dz}): {@link #GROUND_COLOUR} lit by the
     * day-night light, glowing warm only when looking toward a low sun (Bright: only fog between the player and the
     * rising sun is orange; never very blue; the rest doesn't change as the camera turns).
     */
    public static float[] groundColour(ClientLevel level, float partial, double dx, double dy, double dz) {
        double a = level.getTimeOfDay(partial) * Math.PI * 2;
        double day = Math.max(0, Math.min(1, Math.cos(a) * 2 + 0.5));
        double light = 0.1 + 0.9 * day;
        // The sun crosses the sky east (+x) to west about the z axis.
        double sx = -Math.sin(a), sy = Math.cos(a);
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double glow = 0;
        if (len > 1e-6) {
            double toward = Math.max(0, (dx * sx + dy * sy) / len);
            double low = 1 - smoothstep((sy - 0.05) / 0.35);
            double up = smoothstep((sy + 0.12) / 0.15);
            glow = 0.75 * Math.pow(toward, 5) * low * up;
        }
        float[] out = new float[3];
        for (int k = 0; k < 3; k++) {
            double c = GROUND_COLOUR[k] + (GROUND_SUNLIT[k] - GROUND_COLOUR[k]) * glow;
            out[k] = (float) clamp(c * Math.max(light, 0.6 * glow));
        }
        return out;
    }

    /** How much the camera sees ground fog's colour as its fog (inside it, by how thick), 0-1. */
    private static double groundWeight(double cameraY) {
        if (groundExtinction() <= 0) {
            return 0;
        }
        return smoothstep((groundTop - cameraY) / GROUND_EDGE) * Math.min(1, groundDensity * 2.5) * exposure;
    }

    private static double smoothstep(double t) {
        double c = t < 0 ? 0 : Math.min(1, t);
        return c * c * (3 - 2 * c);
    }

    /** How far a ray to the sky counts through the fog, blocks: as far as the clouds are drawn. */
    public static float skyPath() {
        return (float) (FogTuning.skyPathLength > 0 ? FogTuning.skyPathLength : CloudConfig.drawDistance());
    }

    /**
     * Sets {@code air_fog.glsl}'s uniforms on {@code shader} ({@link #bands}, the camera's height, {@link #skyPath}):
     * no fog when there are no bands.
     */
    public static void uploadAirFog(net.minecraft.client.renderer.ShaderInstance shader, double cameraY) {
        FogModel.Band[] b = bands();
        FogModel.Band a = b == null ? FogModel.Band.NONE : b[0];
        FogModel.Band c = b == null ? FogModel.Band.NONE : b[1];
        shader.safeGetUniform("FogBandA").set((float) a.extinction(), (float) a.bottom(), (float) a.top(), 0f);
        shader.safeGetUniform("FogBandB").set((float) c.extinction(), (float) c.bottom(), (float) c.top(), 0f);
        shader.safeGetUniform("CameraY").set((float) cameraY);
        shader.safeGetUniform("FogPath").set(skyPath());
    }

    /** The air's extinction in the rain band, as if out in the open (rain, snow and the storm's haze). */
    private static double airExtinction(float partial) {
        return FogTuning.extinction(rain, snow, ClientStorm.darkness(partial));
    }

    /** The air's extinction at the camera, as if out in the open. */
    public static double extinction(float partial) {
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        double air = stormExtinction(partial);
        double ground = groundExtinction();
        if (ground > 0) {
            // Camera-only (Bright, 2026-12-04): inside the fog the terrain all round is fogged by it.
            double t = Math.max(0, Math.min(1, (groundTop - cam.y) / GROUND_EDGE));
            air += ground * t * t * (3 - 2 * t);
        }
        return air;
    }

    /** The rain, snow and storm haze's share of the extinction at the camera (what tints the fog stormy). */
    private static double stormExtinction(float partial) {
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        return cam.y < base ? airExtinction(partial) : 0;
    }

    /**
     * How far the sky and the fog are turned to the storm's colour (0-1). The sky and the fog use the same amount and
     * the same colour, so the horizon has no seam.
     */
    public static double skyTint(float partial) {
        if (!FogTuning.enabled) {
            return 0;
        }
        // Ground fog keeps the sky's own fog colour (a pale morning grey), not the storm's.
        return FogTuning.tint(stormExtinction(partial));
    }

    /**
     * The storm's colour (Bright, 2026-10-09): a dark blue-grey in rain and storms ({@link FogTuning#rainFogColour}),
     * a pale whitish grey in snow ({@link FogTuning#snowFogColour}), eased between them as what falls turns from rain
     * to snow; lit by the day-night light ({@link FogTuning#rainNightBrightness} of it at night), and darker as the
     * storm darkens ({@link FogTuning#stormDarkening}; snow less so).
     */
    public static Vec3 stormColour(ClientLevel level, float partial) {
        double day = Math.max(0, Math.min(1, Math.cos(level.getTimeOfDay(partial) * Math.PI * 2) * 2 + 0.5));
        double night = FogTuning.rainNightBrightness;
        double light = night + (1 - night) * day;
        double[] rainC = FogTuning.rainFogColour;
        double[] snowC = FogTuning.snowFogColour;
        double s = Math.max(0, Math.min(1, snow));
        double d = ClientStorm.darkness(partial);
        double b = light * (1 - FogTuning.stormDarkening * d * (1 - 0.7 * s));
        return new Vec3(clamp((rainC[0] + (snowC[0] - rainC[0]) * s) * b),
                clamp((rainC[1] + (snowC[1] - rainC[1]) * s) * b),
                clamp((rainC[2] + (snowC[2] - rainC[2]) * s) * b));
    }

    /** {@code colour} turned toward the storm's colour by {@link #skyTint}. */
    public static Vec3 stormTinted(ClientLevel level, float partial, Vec3 colour) {
        double k = skyTint(partial);
        if (k <= 1e-4) {
            return colour;
        }
        Vec3 c = stormColour(level, partial);
        return colour.add(c.subtract(colour).scale(k));
    }

    /** Whether the terrain fog is the overhaul's exponential one (not with a shader pack, which draws its own). */
    public static boolean exponential() {
        return FogTuning.enabled && !IrisCompat.packInUse();
    }

    // ---- per tick: the rain at the camera ------------------------------------------------------------------------

    private static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || !FogTuning.enabled) {
            reset();
            return;
        }
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        BlockPos at = BlockPos.containing(cam);
        double target;
        boolean snowing;
        double baseTarget = base;
        if (LocalWeather.enabled(level)) {
            LocalWeather.Here here = LocalWeather.at(level, cam.x, cam.y, cam.z);
            target = here.falling() ? here.strength() : 0;
            snowing = here.snow();
            double b = baseOf(level, here);
            if (Double.isFinite(b)) {
                baseTarget = b;
            }
        } else {
            // The pack's rain model is off: follow the game's own rain.
            target = level.isRaining() ? level.getRainLevel(1f) : 0;
            snowing = level.getBiome(at).value().coldEnoughToSnow(at);
            baseTarget = Math.max(CloudScale.MIN_BASE_Y, cam.y + 64);
        }
        // Sky light rather than a yes/no "can see the sky": under an overhang or in a doorway the fog is partial.
        double open = level.getBrightness(LightLayer.SKY, at) / 15.0;
        double seconds = FogTuning.rainEaseSeconds;
        double a = seconds <= 0 ? 1 : 1 - Math.exp(-1 / (seconds * 20));
        rain += (target - rain) * a;
        exposure += (open - exposure) * a;
        snow += ((snowing ? 1 : 0) - snow) * a;
        base += (baseTarget - base) * a;
        // Ground fog from the server's sync, eased (its top jumps when the low ground under the player changes).
        double[] g = dev.brights0ng.meteodyne.rain.ClientWeather.groundFog();
        double ga = 1 - Math.exp(-1 / (GROUND_EASE_SECONDS * 20));
        if (g[0] > 0.01 && Double.isFinite(g[1])) {
            groundTop = Double.isFinite(groundTop) ? groundTop + (g[1] - groundTop) * ga : g[1];
        }
        groundDensity += (Math.max(0, g[0]) - groundDensity) * ga;
        // Snap to none only once the fog is going (a first step toward fog is itself below this).
        if (!(g[0] > 0.01) && groundDensity < 0.005) {
            groundDensity = 0;
            groundTop = Double.NEGATIVE_INFINITY;
        }
    }

    /** The base of the cloud {@code here}'s rain falls from, or NaN. */
    private static double baseOf(ClientLevel level, LocalWeather.Here here) {
        if (here.region() == null) {
            return Double.NaN;
        }
        for (RainModel.Cloud c : LocalWeather.clouds(level)) {
            if (here.region().equals(c.region())) {
                return c.baseY();
            }
        }
        return Double.NaN;
    }

    private static void reset() {
        rain = 0;
        exposure = 0;
        snow = 0;
        base = CloudScale.MIN_BASE_Y;
        groundDensity = 0;
        groundTop = Double.NEGATIVE_INFINITY;
        inside = null;
        frameTick = Long.MIN_VALUE;
    }

    // ---- per frame: the cloud around the camera ------------------------------------------------------------------

    /** Works out {@link #inside} once per frame (the fog events and the renderers all read it). */
    private static void updateFrame(Camera camera) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || !FogTuning.enabled || !CloudRenderer.active(level)) {
            inside = null;
            return;
        }
        // The same moment the clouds are drawn at (CloudRenderer).
        float partial = mc.getTimer().getGameTimeDeltaPartialTick(false);
        long tick = level.getGameTime();
        Vec3 pos = camera.getPosition();
        if (tick == frameTick && partial == framePartial && pos.equals(frameCamera)) {
            return;
        }
        frameTick = tick;
        framePartial = partial;
        frameCamera = pos;
        inside = camera.getFluidInCamera() == FogType.NONE
                ? CloudInterior.at(pos.x, pos.y, pos.z, tick + (double) partial) : null;
    }

    private static void onFogColour(ViewportEvent.ComputeFogColor event) {
        updateFrame(event.getCamera());
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || !FogTuning.enabled) {
            return;
        }
        CloudInterior.Inside in = inside;
        if (in != null) {
            Vec3 tint = CloudRenderer.tint(level, (float) event.getPartialTick());
            event.setRed((float) clamp(in.red() * tint.x));
            event.setGreen((float) clamp(in.green() * tint.y));
            event.setBlue((float) clamp(in.blue() * tint.z));
            return;
        }
        float partial = (float) event.getPartialTick();
        // Inside ground fog: its own whitish colour, warm only toward a low sun (fog pass 2).
        double gw = groundWeight(event.getCamera().getPosition().y);
        if (gw > 1e-3) {
            Vector3f look = event.getCamera().getLookVector();
            float[] g = groundColour(level, partial, look.x(), look.y(), look.z());
            event.setRed((float) (event.getRed() + (g[0] - event.getRed()) * gw));
            event.setGreen((float) (event.getGreen() + (g[1] - event.getGreen()) * gw));
            event.setBlue((float) (event.getBlue() + (g[2] - event.getBlue()) * gw));
        }
        if (skyTint(partial) <= 1e-4) {
            return;
        }
        Vec3 c = stormTinted(level, partial, new Vec3(event.getRed(), event.getGreen(), event.getBlue()));
        event.setRed((float) clamp(c.x));
        event.setGreen((float) clamp(c.y));
        event.setBlue((float) clamp(c.z));
    }

    private static void onRenderFog(ViewportEvent.RenderFog event) {
        if (event.getType() != FogType.NONE || !FogTuning.enabled) {
            return;
        }
        updateFrame(event.getCamera());
        float far = event.getFarPlaneDistance();
        float near = event.getNearPlaneDistance();
        CloudInterior.Inside in = inside;
        if (in != null) {
            float visibility = (float) in.visibility();
            event.setFarPlaneDistance(Math.min(far, visibility));
            event.setNearPlaneDistance(0);
            event.setFogShape(FogShape.SPHERE);
            event.setCanceled(true);
            return;
        }
        if (blinded(event.getCamera()) || !overworldFog()) {
            return;
        }
        // The extinction at the camera, scaled by how open it is: a house in a storm isn't full of fog.
        double ext = extinction((float) event.getPartialTick()) * exposure;
        if (exponential()) {
            if (event.getMode() == FogRenderer.FogMode.FOG_SKY) {
                // The sky is fogged per direction by the sky pass (SkyFogRenderer), as the clouds are.
                return;
            }
            double end = FogModel.fogEnd(ext, far);
            event.setFarPlaneDistance((float) end);
            event.setNearPlaneDistance(FogModel.encodeStart(ext));
            event.setCanceled(true);
            return;
        }
        // A shader pack: plain fog values, start at the camera once the fog matters.
        if (ext * far < 1e-3) {
            return;
        }
        double end = Math.min(far, FogModel.visibilityFor(ext));
        double w = FogTuning.tint(ext);
        double gameStart = Math.min(near, far) / far * end;
        event.setFarPlaneDistance((float) end);
        event.setNearPlaneDistance((float) Math.min(near, gameStart * (1 - w)));
        event.setCanceled(true);
    }

    /** Whether blindness or darkness has the camera: the game's own fog for those. */
    private static boolean blinded(Camera camera) {
        return camera.getEntity() instanceof LivingEntity le
                && (le.hasEffect(MobEffects.BLINDNESS) || le.hasEffect(MobEffects.DARKNESS));
    }

    /**
     * Whether the fog is the Overworld's plain air (where the pack's weather lives): not another dimension's own fog
     * (the Nether's, the End's) or a boss's world fog.
     */
    private static boolean overworldFog() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && net.minecraft.world.level.Level.OVERWORLD.equals(mc.level.dimension())
                && !mc.gui.getBossOverlay().shouldCreateWorldFog();
    }

    private static double clamp(double v) {
        return v < 0 ? 0 : Math.min(1, v);
    }

    private FogEffects() {
    }
}
