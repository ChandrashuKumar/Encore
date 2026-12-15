package com.encore.domain;

/**
 * One position report from a video player.
 *
 * <p>A player sends one of these each time 10 more seconds of the video have been played.
 * It is the only message a player ever sends: seeks, pauses, and replays are
 * worked out by the server from the positions.
 *
 * <p>This is a record: it only holds data and cannot be changed after it is created.
 * Java generates the constructor, a getter per field (for example {@code ping.position()}),
 * and {@code equals}, {@code hashCode}, and {@code toString}.
 *
 * @param viewerId  the viewer, or the viewing session.
 * @param sessionId the playback session. The player makes a new one each time playback starts.
 * @param videoId   the video being watched.
 * @param position  the playback position, in whole seconds from the start of the video.
 * @param sequence  starts at 1 for each session and increases by 1 on every ping sent.
 * @param clientTs  the player's clock when the ping was sent, in milliseconds since the epoch.
 */
public record Ping(
        String viewerId,
        String sessionId,
        String videoId,
        int position,
        int sequence,
        long clientTs
) {
}
