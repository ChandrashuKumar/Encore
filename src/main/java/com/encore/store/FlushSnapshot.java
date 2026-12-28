package com.encore.store;

import java.util.HashMap;
import java.util.Map;

/**
 * The counts of every changed video and the positions in each Kafka partition, read from Redis in
 * one script run by {@link RedisFlushReader}.
 *
 * <p>Both were read at the same instant, so the positions say exactly which pings the counts include
 * (D-014). {@link FlushJob} writes both to PostgreSQL in one transaction.
 *
 * <p>Example, for one changed video and two partitions:
 * <pre>
 * curves  = {"vid-1" -> {20 -> 150, 21 -> 148}}
 * offsets = {0 -> 48210, 1 -> 47995}
 * </pre>
 *
 * @param curves  for each changed video id, its counts: second to watched count. Only seconds
 *                that have been watched at least once are present, the same as in the Redis hash.
 * @param offsets for each partition number, the position of the last ping of that partition whose
 *                effects are included in {@code curves}. A partition that has never had a ping
 *                processed is absent.
 */
public record FlushSnapshot(Map<String, Map<Integer, Long>> curves, Map<Integer, Long> offsets) {

    /**
     * Makes read-only copies of both maps, so nothing can change the snapshot after it was read.
     * This runs every time a FlushSnapshot is created; a record lets this short form leave out the
     * parameter list.
     */
    public FlushSnapshot {
        // Map.copyOf copies only the outer map, so each video's inner map is copied first.
        Map<String, Map<Integer, Long>> copied = new HashMap<>();
        curves.forEach((videoId, counts) -> copied.put(videoId, Map.copyOf(counts)));
        curves = Map.copyOf(copied);
        offsets = Map.copyOf(offsets);
    }

    /** True when no video changed since the last flush, so there are no counts to write. */
    public boolean hasNoCurves() {
        return curves.isEmpty();
    }
}
