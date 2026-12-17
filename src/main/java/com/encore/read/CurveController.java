package com.encore.read;

import jakarta.validation.constraints.Min;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Serves a video's curve and its most watched seconds. */
@RestController
@RequestMapping("/v1/curve/{videoId}")
public class CurveController {

    private final CurveSnapshotService snapshots;

    public CurveController(CurveSnapshotService snapshots) {
        this.snapshots = snapshots;
    }

    /** The curve, with one number per {@code bucket} seconds. */
    @GetMapping
    public ResponseEntity<?> curve(
            @PathVariable String videoId,
            @RequestParam(defaultValue = "1") @Min(1) int bucket,
            @RequestHeader(value = HttpHeaders.ACCEPT_ENCODING, required = false) String acceptEncoding) {
        if (bucket != 1) {
            return ResponseEntity.ok(snapshots.bucketed(videoId, bucket));
        }

        // The snapshot already holds the finished JSON, so nothing is converted per request (D-017).
        CurveSnapshot snapshot = snapshots.snapshot(videoId);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                // Stops a cache from giving the compressed answer to a client that cannot unpack it.
                .header(HttpHeaders.VARY, HttpHeaders.ACCEPT_ENCODING);

        if (acceptEncoding != null && acceptEncoding.contains("gzip")) {
            return response.header(HttpHeaders.CONTENT_ENCODING, "gzip").body(snapshot.gzip());
        }
        return response.body(snapshot.json());
    }

    /** The {@code n} most watched seconds. */
    @GetMapping("/peaks")
    public PeaksResponse peaks(
            @PathVariable String videoId,
            @RequestParam(defaultValue = "5") @Min(1) int n) {
        return snapshots.peaks(videoId, n);
    }
}
