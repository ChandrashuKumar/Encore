package com.encore.store;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads, for {@link FlushJob}, the counts of every changed video and the {@code offsets} hash from
 * Redis, and deletes {@code dirty:copying} once they are saved in PostgreSQL (D-014).
 *
 * <p>The read runs the Lua script {@code src/main/resources/redis/read-for-copy.lua}. Redis runs a
 * script as a single command, so no other command can change the counts or the offsets while it
 * reads them.
 */
@Component
public class RedisFlushReader {

    /**
     * A set of the ids of the videos being written to PostgreSQL. The script moves the ids from
     * {@code dirty} into it. It is deleted after PostgreSQL has saved those videos; if saving fails,
     * it stays, and the next run includes its videos again.
     */
    public static final String COPYING_KEY = "dirty:copying";

    private final StringRedisTemplate redis;

    /**
     * The script, loaded once from the file. {@code List.class} tells Spring that the script returns
     * a list. It is the plain {@code List} without a type in angle brackets, because Java cannot write
     * {@code List<Object>.class}; that is why the {@code @SuppressWarnings("rawtypes")} is needed.
     */
    @SuppressWarnings("rawtypes")
    private final RedisScript<List> readScript;

    public RedisFlushReader(StringRedisTemplate redis) {
        this.redis = redis;
        // ClassPathResource finds a file inside src/main/resources (which ends up inside the jar).
        this.readScript = RedisScript.of(new ClassPathResource("redis/read-for-copy.lua"), List.class);
    }

    /**
     * Runs the script and turns its reply into a {@link FlushSnapshot}.
     *
     * @return the counts of every video in {@code dirty:copying} and the {@code offsets} hash, read
     *         at the same instant
     */
    @SuppressWarnings("unchecked")
    public FlushSnapshot read() {
        // The order of the keys is the order the script reads them: KEYS[1], KEYS[2], KEYS[3].
        List<Object> reply = redis.execute(readScript,
                List.of(RedisCurveStore.DIRTY_KEY, COPYING_KEY, RedisCurveStore.OFFSETS_KEY),
                RedisCurveStore.curveKey(""));

        // The script returns {curves, offsets}.
        List<Object> curveEntries = (List<Object>) reply.get(0);
        List<Object> offsetsFlat = (List<Object>) reply.get(1);

        // Each entry is [videoId, [second, count, second, count, ...]].
        Map<String, Map<Integer, Long>> curves = new HashMap<>();
        for (Object item : curveEntries) {
            List<Object> entry = (List<Object>) item;
            String videoId = (String) entry.get(0);
            List<Object> countsFlat = (List<Object>) entry.get(1);
            curves.put(videoId, pairsToMap(countsFlat));
        }

        return new FlushSnapshot(curves, pairsToMap(offsetsFlat));
    }

    /**
     * Deletes {@code dirty:copying}. {@link FlushJob} calls this only after PostgreSQL has saved every
     * video in it, together with the positions.
     */
    public void finishCopy() {
        redis.delete(COPYING_KEY);
    }

    /**
     * Turns a flat list of number pairs, as Redis's HGETALL returns them, into a map.
     * Example: ["20", "150", "21", "148"] becomes {20 -> 150, 21 -> 148}.
     *
     * @param flat field and value taking turns, all as text
     * @return the same pairs, with the fields as {@code Integer} and the values as {@code Long}
     */
    private static Map<Integer, Long> pairsToMap(List<Object> flat) {
        Map<Integer, Long> map = new HashMap<>();
        for (int i = 0; i < flat.size(); i += 2) {
            int field = Integer.parseInt((String) flat.get(i));
            long value = Long.parseLong((String) flat.get(i + 1));
            map.put(field, value);
        }
        return map;
    }
}
