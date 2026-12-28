package com.encore.store;

import com.encore.config.EncoreProperties;
import com.encore.domain.ViewerRecord;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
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

    public RedisCurveStore(StringRedisTemplate redis, EncoreProperties props) {
        this.redis = redis;
        this.curveTtl = props.curve().idleTtl();
        this.viewerTtl = props.viewerRecord().ttl();
    }

    /** The Redis key of one video's curve. */
    public static String curveKey(String videoId) {
        return "curve:" + videoId;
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
        }

        // Every processed ping moves the saved position, credited or not. Queued in the same
        // transaction, so the counts and the position always describe the same pings (D-014).
        ops.opsForHash().put(OFFSETS_KEY, String.valueOf(partition), String.valueOf(offset));
    }
}
