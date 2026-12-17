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
 * <p>One ping's increments and its viewer record are written in one Redis transaction, so after
 * a failure either both changed or neither did. That is what lets rule R1 ignore a retried ping
 * safely (FR-3).
 */
@Component
public class RedisCurveStore {

    /** A set of the video ids whose curve changed since the last flush to PostgreSQL. */
    public static final String DIRTY_KEY = "dirty";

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
     * Adds 1 to each credited second and saves the viewer's new record, all in one transaction.
     *
     * @param seconds the seconds to credit; empty for rules R2 and R4
     * @param record  the viewer record to save
     */
    public void applyPing(String videoId, String viewerId, List<Integer> seconds, ViewerRecord record) {
        // A SessionCallback keeps every command on one connection, which a transaction requires.
        redis.execute(new SessionCallback<List<Object>>() {
            @Override
            @SuppressWarnings("unchecked")
            public <K, V> List<Object> execute(RedisOperations<K, V> operations) throws DataAccessException {
                RedisOperations<String, String> ops = (RedisOperations<String, String>) operations;
                ops.multi();
                queueCommands(ops, videoId, viewerId, seconds, record);
                return ops.exec();
            }
        });
    }

    /** Queues the ping's commands inside an open transaction. Nothing runs until EXEC. */
    private void queueCommands(RedisOperations<String, String> ops, String videoId, String viewerId,
                               List<Integer> seconds, ViewerRecord record) {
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
    }
}
