package com.encore.store;

import com.encore.domain.ViewerRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Reads viewer records from Redis. Each record is a hash at {@code viewer:<videoId>:<viewerId>}
 * with the fields {@code sid}, {@code pos}, {@code seq} and {@code ts}.
 *
 * <p>Records are written by {@link RedisCurveStore}, in the same transaction as the counts.
 */
@Component
public class RedisViewerStore {

    public static final String SID = "sid";
    public static final String POS = "pos";
    public static final String SEQ = "seq";
    public static final String TS = "ts";

    private final StringRedisTemplate redis;

    public RedisViewerStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** The Redis key of one viewer's record for one video. */
    public static String key(String videoId, String viewerId) {
        return "viewer:" + videoId + ":" + viewerId;
    }

    /**
     * The viewer's record for this video, or {@code null} if Redis has none.
     */
    public ViewerRecord find(String videoId, String viewerId) {
        Map<Object, Object> fields = redis.opsForHash().entries(key(videoId, viewerId));

        // A missing key comes back as an empty map, not as null.
        if (fields.isEmpty()) {
            return null;
        }

        String sessionId = (String) fields.get(SID);
        int pos = Integer.parseInt((String) fields.get(POS));
        int seq = Integer.parseInt((String) fields.get(SEQ));
        long ts = Long.parseLong((String) fields.get(TS));

        return new ViewerRecord(sessionId, pos, seq, ts);
    }
}
