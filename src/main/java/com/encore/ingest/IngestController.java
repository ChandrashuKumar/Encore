package com.encore.ingest;

import com.encore.config.EncoreProperties;
import com.encore.web.ErrorResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** The ingest endpoint: {@code POST /v1/pings}. */
@RestController
@RequestMapping("/v1")
public class IngestController {

    private final PingPublisher publisher;
    private final int maxPosition;

    public IngestController(PingPublisher publisher, EncoreProperties props) {
        this.publisher = publisher;
        this.maxPosition = props.video().maxDurationSeconds();
    }

    /**
     * Validates the ping, publishes it to Kafka, and answers {@code 202 Accepted}.
     *
     * <p>{@code @Valid} makes Spring check the annotations on {@link PingRequest} before this
     * method runs. If any check fails, this method is never called, and the error handler
     * answers {@code 400}. A {@link LogUnavailableException} from the publisher is also left
     * to the error handler, which answers {@code 503}.
     */
    @PostMapping("/pings")
    public ResponseEntity<?> ingest(@Valid @RequestBody PingRequest request) {
        // The upper limit comes from settings, so it cannot be an annotation on PingRequest.
        if (request.position() > maxPosition) {
            return ResponseEntity.badRequest().body(ErrorResponse.validationFailed(
                    Map.of("position", "must be less than or equal to " + maxPosition)));
        }

        publisher.publish(request.toPing());
        return ResponseEntity.accepted().build();
    }
}
