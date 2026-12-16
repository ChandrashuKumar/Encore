package com.encore.ingest;

/**
 * Thrown when Kafka does not confirm a ping within the publish timeout, or refuses it.
 * The error handler turns it into {@code 503 log_unavailable} with {@code Retry-After: 2}.
 */
public class LogUnavailableException extends RuntimeException {

    public LogUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
