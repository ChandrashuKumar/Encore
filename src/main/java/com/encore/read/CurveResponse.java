package com.encore.read;

import java.time.Instant;

/**
 * The JSON body of {@code GET /v1/curve/{videoId}}.
 *
 * @param videoId       the video.
 * @param duration      the length of the video, in seconds.
 * @param bucketSeconds how many seconds each number in {@code watched} covers.
 * @param watched       the watched count of each bucket. These are {@code long} because adding up
 *                      many busy seconds can pass the largest {@code int}.
 * @param snapshotAt    when the curve was built.
 */
public record CurveResponse(
        String videoId,
        int duration,
        int bucketSeconds,
        long[] watched,
        Instant snapshotAt
) {
}
