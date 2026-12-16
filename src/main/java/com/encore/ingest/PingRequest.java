package com.encore.ingest;

import com.encore.domain.Ping;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * The JSON body of {@code POST /v1/pings}, as it arrives over HTTP.
 *
 * <p>The number fields are boxed types ({@code Integer}, {@code Long}) so that a missing field
 * arrives as {@code null} and fails {@code @NotNull}, instead of silently becoming {@code 0}.
 * The upper limit on {@code position} comes from settings, so it is checked in the controller.
 */
public record PingRequest(
        @NotBlank String viewerId,
        @NotBlank String sessionId,
        @NotBlank String videoId,
        @NotNull @Min(0) Integer position,
        @NotNull @Min(1) Integer sequence,
        @NotNull Long clientTs) {

    /** Converts a validated request into a domain ping. Call it only after validation has passed. */
    public Ping toPing() {
        return new Ping(viewerId, sessionId, videoId, position, sequence, clientTs);
    }
}
