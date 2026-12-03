// Written by Claude (GreedyFluids M7d, the debug view; Bright, 2026-11-15); edited by Claude (M8b b4: secondaries;
// cells drawn only near the camera; M8b5a: coloured by the air's temperature on a fixed scale).
// Edited by Claude: ships' regions drawn through the ship's pose (M9c).
package dev.brights0ng.meteodyne.airflow.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import dev.brights0ng.meteodyne.airflow.AirflowView;
import dev.brights0ng.meteodyne.heat.world.client.HeatViewClient;
import dev.brights0ng.meteodyne.ships.Ships;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Vector3d;

/**
 * Draws airflow's debug view ({@code /meteodyne airflow show}; {@link AirflowView}), from the server's latest update
 * (once a second) until the view is turned off:
 * <ul>
 *   <li><b>Tiles:</b> each tile's outline, coloured by state: green running, cyan running beside a player's tile (a
 *       secondary, M8b b4), grey running with no player in it (its grace period), yellow reading its sections or
 *       building, red failed.</li>
 *   <li><b>Air:</b> the legacy heat view's cubes coloured by the air's temperature on a fixed scale (M8b5a; Bright,
 *       2026-11-17: the colours match a thermometer's reading): {@link HeatViewClient#colour} of its difference from
 *       {@link #PIVOT}, pale at 15 C, yellow at 20, orange at 30, red at 45, magenta from 60, light blue at 10, dark
 *       blue from -5. Cells within 0.05 C of their background aren't sent. Drawn within {@link #CELL_RANGE} blocks of
 *       the camera (Bright,
 *       2026-11-17: whole tiles of cubes cost too much frame time), and a white arrow along the air's velocity there,
 *       0.4 blocks at 1 m/s or more, shorter below, none under 0.02 m/s.</li>
 *   <li><b>Ships (M9c):</b> a ship's region comes in its plot; its outline, cubes and arrows are carried through the
 *       ship's pose as drawn this frame (as {@link HeatViewClient} draws a ship's legacy regions), and it isn't drawn
 *       while the ship isn't known here.</li>
 * </ul>
 */
public final class AirflowViewClient {

    private static final float ARROW = 0.4f;
    private static final float FULL_SPEED = 1f;
    private static final float CALM = 0.02f;
    /** Cells further than this from the camera are not drawn, blocks (tile outlines always are). */
    static final float CELL_RANGE = 10f;
    /** The temperature the colour scale is pale at, C (M8b5a). */
    static final float PIVOT = 15f;

    /** A tile on show: its latest frame's parts. */
    private record Tile(int frame, List<AirflowView.Payload> parts) {
    }

    private static final Map<Integer, Tile> TILES = new ConcurrentHashMap<>();

    /** A message from the server. */
    public static void accept(AirflowView.Payload p) {
        switch (p.kind()) {
            case AirflowView.Payload.OFF -> TILES.clear();
            case AirflowView.Payload.END -> TILES.values().removeIf(t -> t.frame() != p.frame());
            default -> TILES.compute(p.id(), (id, old) -> {
                Tile t = old != null && old.frame() == p.frame() ? old
                        : new Tile(p.frame(), java.util.Collections.synchronizedList(new ArrayList<>()));
                t.parts().add(p);
                return t;
            });
        }
    }

    /** Forgets everything shown (logging out). */
    public static void clear() {
        TILES.clear();
    }

    public static void onRenderStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS || TILES.isEmpty()
                || Minecraft.getInstance().level == null) {
            return;
        }
        Vec3 cam = event.getCamera().getPosition();
        MultiBufferSource.BufferSource buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        PoseStack.Pose pose = new PoseStack().last();
        List<AirflowView.Payload> parts = new ArrayList<>();
        for (Tile t : TILES.values()) {
            synchronized (t.parts()) {
                parts.addAll(t.parts());
            }
        }

        // Each part's ship pose (M9c): null for a tile in the world; a ship's region not known here isn't drawn
        net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
        Map<AirflowView.Payload, Ships.Pose> poses = new java.util.IdentityHashMap<>();
        List<AirflowView.Payload> shown = new ArrayList<>();
        for (AirflowView.Payload p : parts) {
            if (Ships.get().inPlot(level, new ChunkPos(p.ox() >> 4, p.oz() >> 4))) {
                Ships.Pose ship = Ships.get().renderPose(level, p.ox() >> 4, p.oz() >> 4);
                if (ship == null) {
                    continue;
                }
                poses.put(p, ship);
            }
            shown.add(p);
        }
        parts = shown;
        Vector3d at = new Vector3d();

        VertexConsumer quads = buffers.getBuffer(RenderType.debugQuads());
        float r2 = CELL_RANGE * CELL_RANGE;
        for (AirflowView.Payload p : parts) {
            Ships.Pose ship = poses.get(p);
            if (ship == null && !near(p, cam)) {
                continue;
            }
            for (int i = 0; i < p.count(); i++) {
                centre(p, i, ship, at);
                float x = (float) (at.x - cam.x), y = (float) (at.y - cam.y), z = (float) (at.z - cam.z);
                if (x * x + y * y + z * z > r2) {
                    continue;
                }
                int rgb = HeatViewClient.colour(p.celsius(i) - PIVOT);
                HeatViewClient.cube(quads, pose, x, y, z, (rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
            }
        }
        buffers.endBatch(RenderType.debugQuads());

        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        Vector3d vel = new Vector3d();
        for (AirflowView.Payload p : parts) {
            Ships.Pose ship = poses.get(p);
            if (ship == null && !near(p, cam)) {
                continue;
            }
            for (int i = 0; i < p.count(); i++) {
                centre(p, i, ship, at);
                float x = (float) (at.x - cam.x), y = (float) (at.y - cam.y), z = (float) (at.z - cam.z);
                if (x * x + y * y + z * z > r2) {
                    continue;
                }
                vel.set(p.velocity(i, 0), p.velocity(i, 1), p.velocity(i, 2));
                if (ship != null) {
                    ship.transformNormal(vel); // the plot's axes turned as the ship is
                }
                float u = (float) vel.x, v = (float) vel.y, w = (float) vel.z;
                float speed = (float) Math.sqrt(u * u + v * v + w * w);
                if (speed < CALM) {
                    continue;
                }
                float length = ARROW * Math.min(1, speed / FULL_SPEED) / speed;
                HeatViewClient.line(lines, pose, x, y, z, x + u * length, y + v * length, z + w * length);
            }
        }
        java.util.Set<Integer> outlined = new java.util.HashSet<>();
        for (AirflowView.Payload p : parts) {
            if (outlined.add(p.id())) {
                outline(lines, pose, p, cam, poses.get(p));
            }
        }
        buffers.endBatch(RenderType.lines());
    }

    /** Cell {@code i}'s middle in the world, through the ship's pose if it is a ship's. */
    private static void centre(AirflowView.Payload p, int i, Ships.Pose ship, Vector3d out) {
        out.set(p.ox() + p.dx(i) + 0.5, p.oy() + p.dy(i) + 0.5, p.oz() + p.dz(i) + 0.5);
        if (ship != null) {
            ship.transformPosition(out);
        }
    }

    /** Whether any of the tile's cells could lie within {@link #CELL_RANGE} of the camera (skips far tiles whole). */
    private static boolean near(AirflowView.Payload p, Vec3 cam) {
        double dx = Math.max(0, Math.max(p.ox() - cam.x, cam.x - (p.ox() + p.sx())));
        double dy = Math.max(0, Math.max(p.oy() - cam.y, cam.y - (p.oy() + p.sy())));
        double dz = Math.max(0, Math.max(p.oz() - cam.z, cam.z - (p.oz() + p.sz())));
        return dx * dx + dy * dy + dz * dz <= (double) CELL_RANGE * CELL_RANGE;
    }

    private static void outline(VertexConsumer lines, PoseStack.Pose pose, AirflowView.Payload p, Vec3 cam,
                                Ships.Pose ship) {
        int state = p.state() & ~(AirflowView.EMPTY | AirflowView.SECONDARY);
        boolean empty = (p.state() & AirflowView.EMPTY) != 0;
        boolean secondary = (p.state() & AirflowView.SECONDARY) != 0;
        int rgb = switch (state) {
            case AirflowView.RUNNING -> empty ? 0x9A9A9A : secondary ? 0x40C8E8 : 0x40E040;
            case AirflowView.FAILED -> 0xFF3030;
            default -> 0xFFD020;
        };
        double x0 = p.ox(), y0 = p.oy(), z0 = p.oz();
        double x1 = x0 + p.sx(), y1 = y0 + p.sy(), z1 = z0 + p.sz();
        double[][] box = {
                {x0, y0, z0, x1, y0, z0}, {x0, y1, z0, x1, y1, z0}, {x0, y0, z1, x1, y0, z1}, {x0, y1, z1, x1, y1, z1},
                {x0, y0, z0, x0, y1, z0}, {x1, y0, z0, x1, y1, z0}, {x0, y0, z1, x0, y1, z1}, {x1, y0, z1, x1, y1, z1},
                {x0, y0, z0, x0, y0, z1}, {x1, y0, z0, x1, y0, z1}, {x0, y1, z0, x0, y1, z1}, {x1, y1, z0, x1, y1, z1}};
        Vector3d a = new Vector3d(), b = new Vector3d();
        for (double[] corners : box) {
            a.set(corners[0], corners[1], corners[2]);
            b.set(corners[3], corners[4], corners[5]);
            if (ship != null) { // a ship's region's box, turned and moved as the ship is
                ship.transformPosition(a);
                ship.transformPosition(b);
            }
            float[] e = {(float) (a.x - cam.x), (float) (a.y - cam.y), (float) (a.z - cam.z), (float) (b.x - cam.x),
                    (float) (b.y - cam.y), (float) (b.z - cam.z)};
            float dx = e[3] - e[0], dy = e[4] - e[1], dz = e[5] - e[2];
            float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            lines.addVertex(pose, e[0], e[1], e[2]).setColor((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, 255)
                    .setNormal(pose, dx / len, dy / len, dz / len);
            lines.addVertex(pose, e[3], e[4], e[5]).setColor((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, 255)
                    .setNormal(pose, dx / len, dy / len, dz / len);
        }
    }

    private AirflowViewClient() {
    }
}
