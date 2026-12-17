package com.encore.web;

import com.encore.ingest.LogUnavailableException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Turns exceptions thrown by any controller into HTTP responses with an {@link ErrorResponse} body.
 *
 * <p>{@code @RestControllerAdvice} makes the handlers below apply to every controller. When a
 * controller throws, Spring finds the {@code @ExceptionHandler} whose type matches the exception,
 * calls it, and sends whatever it returns.
 */
@RestControllerAdvice
public class ValidationExceptionHandler {

    /** Seconds a client should wait before retrying after a 503. */
    private static final String LOG_UNAVAILABLE_RETRY_AFTER = "2";

    /** A field of the request failed one of its checks, such as {@code @NotBlank} or {@code @Min}. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleInvalidFields(MethodArgumentNotValidException e) {
        Map<String, String> details = new LinkedHashMap<>();
        for (FieldError fieldError : e.getBindingResult().getFieldErrors()) {
            // A field can fail more than one check; keep the first reason.
            details.putIfAbsent(fieldError.getField(), fieldError.getDefaultMessage());
        }
        return ResponseEntity.badRequest().body(ErrorResponse.validationFailed(details));
    }

    /** The body is not valid JSON, or a field has the wrong type, such as {@code "position":"abc"}. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableBody(HttpMessageNotReadableException e) {
        // e.getMessage() holds parser internals, so it is not sent to the client.
        return ResponseEntity.badRequest().body(ErrorResponse.validationFailed(
                Map.of("body", "must be valid JSON with the expected field types")));
    }

    /** A value in the address failed its check, such as {@code ?bucket=0} with {@code @Min(1)}. */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResponse> handleInvalidParameters(HandlerMethodValidationException e) {
        Map<String, String> details = new LinkedHashMap<>();
        for (ParameterValidationResult result : e.getParameterValidationResults()) {
            details.put(result.getMethodParameter().getParameterName(),
                    result.getResolvableErrors().get(0).getDefaultMessage());
        }
        return ResponseEntity.badRequest().body(ErrorResponse.validationFailed(details));
    }

    /** A value in the address is not a number, such as {@code ?n=abc}. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleWrongParameterType(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.badRequest().body(ErrorResponse.validationFailed(
                Map.of(e.getName(), "must be a whole number")));
    }

    /** Kafka did not confirm the ping in time, or refused it. Not logged: it can happen for every ping. */
    @ExceptionHandler(LogUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleLogUnavailable(LogUnavailableException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, LOG_UNAVAILABLE_RETRY_AFTER)
                .body(ErrorResponse.of(ErrorResponse.LOG_UNAVAILABLE));
    }
}
