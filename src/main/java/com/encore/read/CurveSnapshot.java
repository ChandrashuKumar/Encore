package com.encore.read;

import java.time.Instant;

/**
 * One video's curve, built once and served unchanged until it expires from the cache.
 *
 * <p>Every request shares the same arrays, so nothing may change them after the snapshot is built.
 *
 * @param videoId    the video.
 * @param watched    how many times each second was watched; index 0 is second 0.
 * @param snapshotAt when this snapshot was built.
 * @param json       the finished response for one-second buckets, ready to send.
 * @param gzip       the same response, compressed.
 */
public record CurveSnapshot(
        String videoId,
        int[] watched,
        Instant snapshotAt,
        byte[] json,
        byte[] gzip
) {
}
