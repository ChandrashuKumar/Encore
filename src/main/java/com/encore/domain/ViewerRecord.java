package com.encore.domain;

/**
 * What the worker remembers about one viewer on one video, between two pings.
 *
 * <p>The counting rules compare each new ping with this record to decide what the viewer did
 * since the last ping: kept watching, skipped, rewound, paused, or retried.
 *
 * @param sessionId the playback session of the last ping accepted for this viewer.
 * @param pos       the position of the last ping accepted for this viewer, in whole seconds.
 * @param seq       the sequence of the last ping accepted for this viewer.
 * @param ts        the time the last ping entered the log, in milliseconds since the epoch.
 */
public record ViewerRecord(
        String sessionId,
        int pos,
        int seq,
        long ts
) {
}
