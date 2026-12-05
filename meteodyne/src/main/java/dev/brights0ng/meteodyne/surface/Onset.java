package dev.brights0ng.meteodyne.surface;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * When precipitation began reaching each chunk, so nothing lands before it has had time to fall (Bright, 2026-12-05:
 * snow was settling before any flakes were seen). What falls from a cloud base {@code h} blocks up at {@code v} m/s
 * takes {@code h / v} seconds to arrive; snow, at 1.2 m/s, can take over a minute.
 *
 * <p>Per chunk, not per column: a column is visited about once an in-game hour, a chunk once a second. A chunk counts as
 * getting precipitation from the first visit that finds any falling in it, and stops counting after {@link #RESET}
 * ticks of visits that find none (a patchy edge shouldn't restart the clock). Pure Java, tested.
 */
public final class Onset {

    /** Ticks without precipitation after which a chunk's onset is forgotten. */
    public static final long RESET = 200;
    private static final int SIZE = 8192;

    private record Seen(long start, long last) {
    }

    private final Map<Long, Seen> chunks = new LinkedHashMap<>(1024, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Seen> eldest) {
            return size() > SIZE;
        }
    };

    /**
     * Records a visit to chunk {@code key} at tick {@code now} ({@code falling}: whether anything was falling in it) and
     * returns the ticks since precipitation began reaching it, or -1 if none is.
     */
    public long observe(long key, boolean falling, long now) {
        Seen s = chunks.get(key);
        if (s != null && (now < s.last() || now - s.last() > RESET)) {
            chunks.remove(key);
            s = null;
        }
        if (!falling) {
            return s == null ? -1 : now - s.start();
        }
        s = new Seen(s == null ? now : s.start(), now);
        chunks.put(key, s);
        return now - s.start();
    }

    /** Whether what took {@code fallSeconds} to fall has arrived, {@code since} ticks after the onset. */
    public static boolean arrived(long since, double fallSeconds) {
        return since >= 0 && since >= fallSeconds * 20;
    }
}
