package com.example.gateway.exception;

import com.example.gateway.api.model.ProblemDetails;
import com.example.gateway.domain.GatewayErrorCode;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

/**
 * Single place where problem responses are produced.
 *
 * <p>INV-3: only the gateway's own {@code gatewayErrorCode} and its derived {@code retryable} flag
 * reach the client. Exception messages, stack traces and downstream text are never copied into the
 * body, so a PAN/CVV that slipped into an exception message could not leak.
 *
 * <p>The body carries exactly the five contract fields and the RFC 7807 diagnostic fields are never
 * set. Status, {@code type} and {@code title} all come from {@link GatewayErrorCode} itself, so this
 * class keeps no error table of its own: adding a code means adding a constant, never editing a
 * {@code switch} here (open/closed).
 *
 * <p>Scoped to the controller package so that unmapped paths and disabled actuator endpoints fall
 * through to Spring's own resolvers (404 / 405) instead of being caught by the Exception catch-all
 * and mislabelled.
 */
@ControllerAdvice(basePackages = "com.example.gateway.controller")
public class GlobalExceptionHandler {

    private static final MediaType PROBLEM_JSON = MediaType.parseMediaType("application/problem+json");

    /** The gateway refused the request (business validation, unroutable merchant). */
    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ProblemDetails> handleGatewayRefusal(InvalidRequestException failure) {
        return problem(GatewayErrorCode.INVALID_REQUEST);
    }

    /** OpenAPI {@code @Valid} failures are stopped at the controller boundary. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetails> handleSchemaViolation(MethodArgumentNotValidException failure) {
        return problem(GatewayErrorCode.INVALID_REQUEST);
    }

    /**
     * {@code Idempotency-Key} is mandatory on {@code POST /v1/payments}, so Spring raises this
     * while resolving the header - before the controller body runs. It needs its own mapping:
     * without it the {@link Exception} catch-all below would report a client mistake as a 500.
     */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ProblemDetails> handleMissingHeader(MissingRequestHeaderException failure) {
        return problem(GatewayErrorCode.INVALID_REQUEST);
    }

    /**
     * The generated {@code @Size(max = 255)} on the mandatory header is enforced by method
     * validation, which runs before the controller body. Without this mapping the {@link Exception}
     * catch-all would answer a permanent client mistake with {@code 500 retryable = true} and invite
     * the caller to replay a request that can never succeed.
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetails> handleConstraintViolation(ConstraintViolationException failure) {
        // The violation message names the offending value, so it is deliberately not copied.
        return problem(GatewayErrorCode.INVALID_REQUEST);
    }

    /** Same key is still in flight: 409, never a downstream call. */
    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ProblemDetails> handleIdempotencyInProgress(IdempotencyConflictException failure) {
        return problem(GatewayErrorCode.IDEMPOTENCY_IN_PROGRESS);
    }

    /** Same key, different request: 422, the first result is not silently replayed. */
    @ExceptionHandler(IdempotencyKeyReusedException.class)
    public ResponseEntity<ProblemDetails> handleIdempotencyKeyReused(IdempotencyKeyReusedException failure) {
        return problem(GatewayErrorCode.IDEMPOTENCY_KEY_REUSED);
    }

    /**
     * INV-5: the outcome is unknown and the specific code was decided where the failure was
     * detected. That code then selects the status: 500, 502, 503 or 504.
     */
    @ExceptionHandler(UncertainOutcomeException.class)
    public ResponseEntity<ProblemDetails> handleUncertainOutcome(UncertainOutcomeException failure) {
        return problem(failure.gatewayErrorCode());
    }

    /** REJECTED payments are never persisted, so a lookup cannot find them. */
    @ExceptionHandler(PaymentNotFoundException.class)
    public ResponseEntity<ProblemDetails> handlePaymentNotFound(PaymentNotFoundException failure) {
        return problem(GatewayErrorCode.PAYMENT_NOT_FOUND);
    }

    /** INV-5 safety net: an unexpected failure may have reached the downstream. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetails> handleUnexpected(Exception failure) {
        return problem(GatewayErrorCode.GATEWAY_INTERNAL_ERROR);
    }

    /**
     * Renders a code as its contracted problem body.
     *
     * <p>The only web-layer decision left is the translation of the contract URN into the generated
     * {@code ProblemDetails.TypeEnum}; status, title and {@code retryable} are lookups on the enum.
     */
    private static ResponseEntity<ProblemDetails> problem(GatewayErrorCode gatewayErrorCode) {
        if (!gatewayErrorCode.isProblemResponse()) {
            // A decline is a 201 payment outcome, so routing one here is a wiring bug rather than a
            // client error: fail loudly instead of emitting a body with a nonsensical status.
            throw new IllegalArgumentException("no HTTP problem mapping for " + gatewayErrorCode);
        }
        ProblemDetails body = new ProblemDetails();
        body.setType(ProblemDetails.TypeEnum.fromValue(gatewayErrorCode.getTypeUrn()));
        body.setTitle(gatewayErrorCode.getTitle());
        body.setStatus(gatewayErrorCode.getHttpStatus());
        body.setGatewayErrorCode(gatewayErrorCode.name());
        body.setRetryable(gatewayErrorCode.isRetryable());
        return ResponseEntity.status(gatewayErrorCode.getHttpStatus())
                .contentType(PROBLEM_JSON)
                .body(body);
    }
}
