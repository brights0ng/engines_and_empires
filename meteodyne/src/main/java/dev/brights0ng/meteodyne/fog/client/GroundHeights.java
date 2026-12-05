package dev.brights0ng.meteodyne.fog.client;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Where ground fog lies, per block column: the top of the ground under any tree canopy (fog forms under the trees, not
 * on them) and on roofs, water and everything else solid. Kept per loaded chunk, worked out a few chunks a tick on the
 * client thread and redone when a chunk (re)loads or the entry gets old. Client thread.
 *
 * <p>The client only has the {@code MOTION_BLOCKING} heightmap (leaves count), so leaves and logs are stepped down
 * through from it, at most {@link #CANOPY} blocks.
 */
final class GroundHeights {

    /** The most blocks of canopy and trunk stepped down through. */
    static final int CANOPY = 40;
    /** Ticks after which an entry is redone (blocks placed or broken since). */
    static final long STALE_TICKS = 1200;

    private record Entry(short[] heights, long tick) {
    }

    private final Map<Long, Entry> chunks = new HashMap<>();

    /** Whether chunk (cx, cz) is known and fresh at {@code now}. */
    boolean fresh(int cx, int cz, long now) {
        Entry e = chunks.get(ChunkPos.asLong(cx, cz));
        return e != null && now - e.tick < STALE_TICKS;
    }

    /** Works chunk (cx, cz) out if it is loaded; false if it isn't. */
    boolean compute(ClientLevel level, int cx, int cz, long now) {
        LevelChunk chunk = (LevelChunk) level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
        if (chunk == null) {
            chunks.remove(ChunkPos.asLong(cx, cz));
            return false;
        }
        int min = level.getMinBuildHeight();
        short[] h = new short[256];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                int floor = Math.max(min, y - CANOPY);
                while (y > floor) {
                    BlockState s = chunk.getBlockState(pos.set(cx * 16 + x, y, cz * 16 + z));
                    if (!(s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS) || s.isAir())) {
                        break;
                    }
                    y--;
                }
                // The ground's top surface: one above its top block. Nothing at all: unknown.
                h[z * 16 + x] = y < min ? Short.MIN_VALUE : (short) (y + 1);
            }
        }
        chunks.put(ChunkPos.asLong(cx, cz), new Entry(h, now));
        return true;
    }

    /** Chunk (cx, cz)'s ground tops ({@code z * 16 + x}; {@link Short#MIN_VALUE} where unknown), or null. */
    short[] chunk(int cx, int cz) {
        Entry e = chunks.get(ChunkPos.asLong(cx, cz));
        return e == null ? null : e.heights;
    }

    /** Forgets a chunk (it was reloaded). */
    void forget(int cx, int cz) {
        chunks.remove(ChunkPos.asLong(cx, cz));
    }

    /** Forgets chunks outside the square of chunks {@code [cx0, cx1] x [cz0, cz1]}, widened by a margin. */
    void keepOnly(int cx0, int cz0, int cx1, int cz1) {
        int m = 4;
        for (Iterator<Long> it = chunks.keySet().iterator(); it.hasNext(); ) {
            long k = it.next();
            int x = ChunkPos.getX(k), z = ChunkPos.getZ(k);
            if (x < cx0 - m || x > cx1 + m || z < cz0 - m || z > cz1 + m) {
                it.remove();
            }
        }
    }

    void clear() {
        chunks.clear();
    }
}
