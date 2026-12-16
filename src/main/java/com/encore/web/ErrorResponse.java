package com.encore.web;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * The JSON body of every error the application sends, for example
 * {@code {"error":"validation_failed","details":{"position":"must be greater than or equal to 0"}}}.
 *
 * <p>{@code details} is only present for {@code validation_failed}; for other errors it is
 * {@code null} and left out of the JSON.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ErrorResponse(String error, Map<String, String> details) {

    public static final String VALIDATION_FAILED = "validation_failed";
    public static final String RATE_LIMITED = "rate_limited";
    public static final String LOG_UNAVAILABLE = "log_unavailable";
    public static final String NOT_FOUND = "not_found";

    /** A 400 body, with one entry per invalid field: field name to reason. */
    public static ErrorResponse validationFailed(Map<String, String> details) {
        return new ErrorResponse(VALIDATION_FAILED, Map.copyOf(details));
    }

    /** A body with only an error code, such as {@link #LOG_UNAVAILABLE}. */
    public static ErrorResponse of(String error) {
        return new ErrorResponse(error, null);
    }
}
