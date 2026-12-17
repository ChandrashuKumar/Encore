package com.encore.read;

import java.time.Instant;
import java.util.List;

/**
 * The JSON body of {@code GET /v1/curve/{videoId}/peaks}.
 *
 * @param videoId    the video.
 * @param peaks      the most watched seconds, highest count first.
 * @param snapshotAt when the curve they come from was built.
 */
public record PeaksResponse(String videoId, List<Peak> peaks, Instant snapshotAt) {

    /** One second of the video, and how many times it was watched. */
    public record Peak(int second, int watched) {
    }
}
