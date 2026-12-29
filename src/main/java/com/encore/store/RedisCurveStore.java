package com.encore.store;

import com.encore.config.EncoreProperties;
import com.encore.domain.ViewerRecord;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads and writes the ping counts. Each video's curve is a hash at {@code curve:<videoId>}, with the second as
 * the field and the watched count as the value.
 *
 * <p>One ping's increments, its viewer record, and the position of the ping in its Kafka partition
 * are written in one Redis transaction, so after a failure either all of them changed or none did.
 */
@Component
public class RedisCurveStore {

    /** A set of the video ids whose curve changed since the last flush to PostgreSQL. */
    public static final String DIRTY_KEY = "dirty";

    /**
     * A hash with one field per Kafka partition: field = the partition number as text ("0" to "11"),
     * value = the position (Kafka calls it the offset) of the last ping of that partition whose
     * effects are in Redis. Example: {"0": "48210", "1": "47995", ...}.
     */
    public static final String OFFSETS_KEY = "offsets";

    private final StringRedisTemplate redis;
    private final Duration curveTtl;
    private final Duration viewerTtl;

    /** The script that adds a video's counts from PostgreSQL once, and sets its marker (D-015). */
    private final RedisScript<Long> loadScript;

    public RedisCurveStore(StringRedisTemplate redis, EncoreProperties props) {
        this.redis = redis;
        this.curveTtl = props.curve().idleTtl();
        this.viewerTtl = props.viewerRecord().ttl();
        // Long.class: the script returns a whole number (1 or 0), which Redis sends as a long.
        this.loadScript = RedisScript.of(new ClassPathResource("redis/load-curve.lua"), Long.class);
    }

    /** The Redis key of one video's curve. */
    public static String curveKey(String videoId) {
        return "curve:" + videoId;
    }

    /**
     * The Redis key of one video's marker, for example "loaded:vid-1".
     *
     * <p>The marker exists when the video's curve in Redis holds the video's full counts. The video's
     * curve holds the full counts when PostgreSQL's counts for the video were added to the video's
     * curve, or when PostgreSQL had no counts for the video (D-015).
     */
    public static String loadedKey(String videoId) {
        return "loaded:" + videoId;
    }

    /**
     * Adds the video's counts from PostgreSQL to the video's curve in Redis, and sets the video's
     * marker. When the video's marker already exists, this method changes nothing.
     *
     * <p>The work runs as one Redis command (the script load-curve.lua). So when two calls for the
     * same video happen at the same time, only one of the two calls adds the counts.
     *
     * @param counts the video's counts from PostgreSQL, second to watched count; empty for a new video
     * @return true if this call loaded the video; false if the video was already loaded before this call
     */
    public boolean loadCurve(String videoId, Map<Integer, Long> counts) {
        // The script reads ARGV[1] as the expiry in seconds, then ARGV[2], ARGV[3], ... as a second
        // and the count of that second, taking turns.
        List<String> args = new ArrayList<>();
        args.add(String.valueOf(curveTtl.toSeconds()));
        for (Map.Entry<Integer, Long> second : counts.entrySet()) {
            args.add(String.valueOf(second.getKey()));
            args.add(String.valueOf(second.getValue()));
        }

        // The script reads KEYS[1] as the curve key and KEYS[2] as the marker key.
        Long loaded = redis.execute(loadScript, List.of(curveKey(videoId), loadedKey(videoId)),
                args.toArray());

        // The script returns 1 when the script loaded the video, and 0 when the video was already loaded.
        return Long.valueOf(1).equals(loaded);
    }

    /**
     * Reads a video's whole curve.
     *
     * @param duration the length of the video, in seconds
     * @return one count per second, {@code duration} numbers long; all zeros for an unknown video
     */
    public int[] readCurve(String videoId, int duration) {
        Map<Object, Object> fields = redis.opsForHash().entries(curveKey(videoId));

        // Seconds nobody watched are missing from Redis, and a new array is already all zeros.
        int[] watched = new int[duration];
        for (Map.Entry<Object, Object> entry : fields.entrySet()) {
            int second = Integer.parseInt((String) entry.getKey());
            int count = Integer.parseInt((String) entry.getValue());
            if (second < duration) {
                watched[second] = count;
            }
        }
        return watched;
    }

    /**
     * Adds 1 to each credited second, saves the viewer's new record, and saves the ping's position
     * in its partition, all in one transaction.
     *
     * @param seconds   the seconds to credit; empty for rules R2 and R4
     * @param record    the viewer record to save
     * @param partition the Kafka partition the ping came from (0 to 11)
     * @param offset    the ping's position in that partition
     */
    public void applyPing(String videoId, String viewerId, List<Integer> seconds, ViewerRecord record,
                          int partition, long offset) {
        // A SessionCallback keeps every command on one connection, which a transaction requires.
        redis.execute(new SessionCallback<List<Object>>() {
            @Override
            @SuppressWarnings("unchecked")
            public <K, V> List<Object> execute(RedisOperations<K, V> operations) throws DataAccessException {
                RedisOperations<String, String> ops = (RedisOperations<String, String>) operations;
                ops.multi();
                queueCommands(ops, videoId, viewerId, seconds, record, partition, offset);
                return ops.exec();
            }
        });
    }

    /**
     * Checks whether the video's {@code loaded:} marker exists, which means the video's curve in Redis
     * holds the video's full counts (D-015). Called by {@code CurveSnapshotService} before reading the
     * curve from Redis.
     *
     * @return true when {@code loaded:{videoId}} exists
     */
    public boolean isLoaded(String videoId) {
        // hasKey throws when Redis is down, and then CurveSnapshotService reads PostgreSQL instead.
        return Boolean.TRUE.equals(redis.hasKey(loadedKey(videoId)));
    }

    /**
     * Checks whether the {@code offsets} hash exists in Redis. Called once, when the app starts, by
     * {@code RecoveryOnStartup} (D-015).
     *
     * @return true when the {@code offsets} hash exists; false when Redis has no {@code offsets} hash
     */
    public boolean hasOffsets() {
        // hasKey throws when Redis is down, and then the app does not start.
        return Boolean.TRUE.equals(redis.hasKey(OFFSETS_KEY));
    }

    /**
     * Saves only the ping's position in its partition. The worker calls this for a ping that rule R1
     * ignores: such a ping changes no count and no viewer record, but it has still been processed,
     * so the saved position must move past it.
     *
     * @param partition the Kafka partition the ping came from (0 to 11)
     * @param offset    the ping's position in that partition
     */
    public void saveOffset(int partition, long offset) {
        // One command, so Redis runs it whole without a transaction. Saved as given, without
        // adding 1: recovery adds 1 itself to find the first ping to read again.
        redis.opsForHash().put(OFFSETS_KEY, String.valueOf(partition), String.valueOf(offset));
    }

    /** Queues the ping's commands inside an open transaction. Nothing runs until EXEC. */
    private void queueCommands(RedisOperations<String, String> ops, String videoId, String viewerId,
                               List<Integer> seconds, ViewerRecord record, int partition, long offset) {
        String curveKey = curveKey(videoId);
        for (int second : seconds) {
            ops.opsForHash().increment(curveKey, String.valueOf(second), 1);
        }

        String viewerKey = RedisViewerStore.key(videoId, viewerId);
        ops.opsForHash().putAll(viewerKey, Map.of(
                RedisViewerStore.SID, record.sessionId(),
                RedisViewerStore.POS, String.valueOf(record.pos()),
                RedisViewerStore.SEQ, String.valueOf(record.seq()),
                RedisViewerStore.TS, String.valueOf(record.ts())));
        // Cleanup only; CountingRules decides whether a record has expired.
        ops.expire(viewerKey, viewerTtl);

        // R2 and R4 credit nothing, so the curve did not change.
        if (!seconds.isEmpty()) {
            ops.expire(curveKey, curveTtl);
            ops.opsForSet().add(DIRTY_KEY, videoId);
            // The marker's expiry moves with the curve's expiry, so the marker and the curve expire
            // together. On a video without a marker, EXPIRE does nothing.
            ops.expire(loadedKey(videoId), curveTtl);
        }

        // Every processed ping moves the saved position, credited or not. Queued in the same
        // transaction, so the counts and the position always describe the same pings (D-014).
        ops.opsForHash().put(OFFSETS_KEY, String.valueOf(partition), String.valueOf(offset));
    }
}
