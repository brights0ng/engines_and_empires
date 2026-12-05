package dev.brights0ng.meteodyne.cloud.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import dev.brights0ng.meteodyne.cloud.CloudSources;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * The clouds in the player's current dimension, refreshed from {@link CloudSources} once per client tick, grouped into
 * formations. Positions come straight from each cloud's drift ({@code CloudDrift}: the server and the client follow
 * the same eased curve, so nothing needs correcting; the old measured-velocity smoothing lagged one update behind and
 * made clouds speed up and slow down, Bright 2026-10-07). Client thread only.
 */
public final class CloudTracker {

    private static List<CloudShape> clouds = List.of();
    private static List<CloudFormation> formations = List.of();
    private static final Map<UUID, CloudShape> BY_ID = new HashMap<>();
    private static double lastTime;
    /**
     * Last tick's grouping: each cloud's formation, and each formation's anchor (the dome its meshes are laid out
     * around), so formations keep their ids and anchors while their membership changes (2026-12-05).
     */
    private static Map<UUID, UUID> lastFormationOf = Map.of();
    private static Map<UUID, UUID> lastAnchorOf = Map.of();

    /** Called once per client tick. */
    public static void tick() {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            clear();
            return;
        }
        String dimension = level.dimension().location().toString();
        double now = level.getGameTime();
        List<CloudShape> raw = CloudSources.client(now).stream().filter(c -> dimension.equals(c.dimension())).toList();
        lastTime = now;
        BY_ID.clear();
        for (CloudShape c : raw) {
            BY_ID.put(c.id(), c);
        }
        clouds = raw;

        Map<UUID, List<CloudShape>> byRegion = new LinkedHashMap<>();
        for (CloudShape c : clouds) {
            byRegion.computeIfAbsent(c.regionId(), k -> new ArrayList<>()).add(c);
        }
        formations = group(byRegion, now, lastFormationOf, lastAnchorOf);
        Map<UUID, UUID> formationOf = new HashMap<>();
        Map<UUID, UUID> anchorOf = new HashMap<>();
        for (CloudFormation f : formations) {
            anchorOf.put(f.regionId(), f.anchor().id());
            for (CloudShape m : f.members()) {
                formationOf.put(m.regionId(), f.regionId());
            }
        }
        lastFormationOf = formationOf;
        lastAnchorOf = anchorOf;
    }

    /**
     * The formations to draw: each simulation cloud on its own, except that layer clouds of one deck that touch are
     * drawn as one, so a deck is a continuous sheet (Bright, 2026-10-07). A merged sheet's id is its lowest cloud id;
     * its members' offsets are taken at {@code now}.
     */
    static List<CloudFormation> group(Map<UUID, List<CloudShape>> byRegion, double now) {
        return group(byRegion, now, Map.of(), Map.of());
    }

    /**
     * As {@link #group(Map, double)}, keeping ids and anchors from the last grouping (2026-12-05, Bright: clouds popped
     * in and out). A merged sheet used to be named after its lowest cloud id and laid out around its lowest dome id,
     * so a cloud joining with a lower id, or the lowest one dissolving, made the whole deck a new formation: its meshes
     * were thrown away and rebuilt from scratch (seconds for a big deck), and could go undrawn meanwhile.
     * <ul>
     *   <li><b>Id:</b> the formation id most of a group's clouds had last time ({@code lastFormationOf}: cloud id to
     *       formation id), bigger groups choosing first, so when a sheet splits its bigger part keeps it; otherwise its
     *       lowest cloud id; never one another group already took.</li>
     *   <li><b>Anchor:</b> the formation's last anchor ({@code lastAnchorOf}: formation id to dome id) while that dome
     *       is still a member; otherwise its lowest dome id.</li>
     * </ul>
     */
    static List<CloudFormation> group(Map<UUID, List<CloudShape>> byRegion, double now, Map<UUID, UUID> lastFormationOf,
                                      Map<UUID, UUID> lastAnchorOf) {
        List<UUID> ids = new ArrayList<>(byRegion.keySet());
        int n = ids.size();
        int[] parent = new int[n];
        dev.brights0ng.meteodyne.cloud.CloudType[] types =
                new dev.brights0ng.meteodyne.cloud.CloudType[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            types[i] = dev.brights0ng.meteodyne.cloud.CloudType.of(
                    byRegion.get(ids.get(i)).getFirst().typeId());
        }
        for (int i = 0; i < n; i++) {
            if (types[i] == null || !types[i].layer()) {
                continue;
            }
            for (int j = i + 1; j < n; j++) {
                if (types[j] == null || !types[j].layer() || types[j].deck != types[i].deck
                        || find(parent, i) == find(parent, j)) {
                    continue;
                }
                if (touch(byRegion.get(ids.get(i)), byRegion.get(ids.get(j)), now)) {
                    parent[find(parent, i)] = find(parent, j);
                }
            }
        }
        Map<Integer, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            groups.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(i);
        }
        // Bigger groups choose their ids first (a split sheet's bigger part keeps the old one); stable otherwise.
        List<List<Integer>> ordered = new ArrayList<>(groups.values());
        ordered.sort((a, b) -> Integer.compare(b.size(), a.size()));
        Set<UUID> taken = new HashSet<>();
        Map<List<Integer>, UUID> chosen = new IdentityHashMap<>();
        for (List<Integer> g : ordered) {
            chosen.put(g, chooseId(g, ids, lastFormationOf, taken));
        }
        List<CloudFormation> out = new ArrayList<>(groups.size());
        for (List<Integer> g : groups.values()) {
            UUID id = chosen.get(g);
            List<CloudShape> members = new ArrayList<>();
            for (int i : g) {
                members.addAll(byRegion.get(ids.get(i)));
            }
            UUID anchor = lastAnchorOf.get(id);
            out.add(g.size() == 1 ? CloudFormation.of(id, members, anchor)
                    : CloudFormation.of(id, members, now, anchor));
        }
        return out;
    }

    /** A group's formation id (see {@link #group(Map, double, Map, Map)}); adds it to {@code taken}. */
    private static UUID chooseId(List<Integer> g, List<UUID> ids, Map<UUID, UUID> lastFormationOf, Set<UUID> taken) {
        Map<UUID, Integer> votes = new HashMap<>();
        UUID lowest = null;
        for (int i : g) {
            UUID r = ids.get(i);
            if (lowest == null || r.compareTo(lowest) < 0) {
                lowest = r;
            }
            UUID was = lastFormationOf.get(r);
            if (was != null && !taken.contains(was)) {
                votes.merge(was, 1, Integer::sum);
            }
        }
        UUID id = null;
        int best = 0;
        for (Map.Entry<UUID, Integer> e : votes.entrySet()) {
            if (e.getValue() > best || (e.getValue() == best && e.getKey().compareTo(id) < 0)) {
                id = e.getKey();
                best = e.getValue();
            }
        }
        if (id == null) {
            id = lowest;
            // (Taken only if another group kept a formation named after one of this group's clouds.)
            while (taken.contains(id)) {
                id = new UUID(id.getMostSignificantBits() ^ 0x5DEECE66DL, id.getLeastSignificantBits() + 1);
            }
        }
        taken.add(id);
        return id;
    }

    /** Whether two clouds' domes touch at time {@code t}. */
    private static boolean touch(List<CloudShape> a, List<CloudShape> b, double t) {
        for (CloudShape p : a) {
            double px = p.xAt(t), pz = p.zAt(t);
            for (CloudShape q : b) {
                double dx = q.xAt(t) - px, dz = q.zAt(t) - pz;
                double r = (p.radius() + q.radius()) * CloudField.LAYER_REACH;
                if (dx * dx + dz * dz < r * r) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    /** Where cloud {@code c}'s centre is at client time {@code t} (ticks, partial allowed). */
    public static double x(CloudShape c, double t) {
        return c.xAt(t);
    }

    public static double z(CloudShape c, double t) {
        return c.zAt(t);
    }

    /** Where cluster {@code id} is drawn at time {@code t}: its centre. NaN if it is no longer tracked. */
    public static double drawnX(UUID id, double t) {
        CloudShape c = BY_ID.get(id);
        return c == null ? Double.NaN : c.xAt(t);
    }

    public static double drawnZ(UUID id, double t) {
        CloudShape c = BY_ID.get(id);
        return c == null ? Double.NaN : c.zAt(t);
    }

    /** Cloud {@code c}'s velocity as of the last client tick (blocks per tick). */
    public static double vx(CloudShape c) {
        return c.vxAt(lastTime);
    }

    public static double vz(CloudShape c) {
        return c.vzAt(lastTime);
    }

    /** The clouds as of the last client tick. */
    public static List<CloudShape> clouds() {
        return clouds;
    }

    /** The clouds grouped by formation, as of the last client tick. */
    public static List<CloudFormation> formations() {
        return formations;
    }

    private static void clear() {
        clouds = List.of();
        formations = List.of();
        BY_ID.clear();
        lastFormationOf = Map.of();
        lastAnchorOf = Map.of();
    }

    private CloudTracker() {
    }
}
