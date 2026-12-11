package com.example.gateway.domain;

/**
 * Business-level error codes exposed to merchants, each carrying its own HTTP representation.
 *
 * <p>INV-3: raw processor/bank error codes never leave the adapter; clients only ever see a value
 * of this enum plus the derived {@link #isRetryable()} flag.
 *
 * <p>Each constant owns its whole mapping - status, {@code type} URN and title - so the vocabulary
 * is defined once, next to the code it describes, instead of in a {@code switch} in the web layer.
 * Adding a code is then a single edit here: {@code GlobalExceptionHandler} needs no change
 * (open/closed). What stays in the web layer is only the translation of the contract URN into the
 * generated {@code ProblemDetails.TypeEnum}.
 *
 * <p>Deliberately framework-free: the status is a primitive {@code int} and the URN a
 * {@link String}, so this domain class acquires no dependency on Spring or on the generated API
 * model.
 *
 * <p>A decline is a business <em>outcome</em> ({@code 201}), not an error response, so
 * {@link #INSUFFICIENT_FUNDS} and {@link #CARD_DECLINED} carry no HTTP problem mapping and report
 * {@code false} from {@link #isProblemResponse()}.
 */
public enum GatewayErrorCode {

    /** Request is invalid (format or business rules) or no processor route is available. */
    INVALID_REQUEST(400, "urn:gateway:error:invalid-request", "Bad Request", false),

    /** Bank declined because of insufficient funds. Only surfaces through ProcessorResult. */
    INSUFFICIENT_FUNDS(false),

    /** Bank declined the card. */
    CARD_DECLINED(false),

    /** Connection refused / DNS failure: the downstream was definitely not reached. */
    PROCESSOR_UNAVAILABLE(503, "urn:gateway:error:processor-unavailable", "Service Unavailable", true),

    /** Read timeout: the downstream may or may not have processed the payment. */
    PROCESSOR_TIMEOUT(504, "urn:gateway:error:processor-timeout", "Gateway Timeout", true),

    /** 5xx / gateway-level failure at the downstream: outcome is uncertain. */
    PROCESSOR_UNCERTAIN(502, "urn:gateway:error:processor-uncertain", "Bad Gateway", true),

    /** The gateway itself failed while handling the request, outcome is uncertain. */
    GATEWAY_INTERNAL_ERROR(500, "urn:gateway:error:internal-error", "Internal Server Error", true),

    /** An idempotent request is still in flight under the same key. */
    IDEMPOTENCY_IN_PROGRESS(409, "urn:gateway:error:idempotency-in-progress", "Conflict", true),

    /** The idempotency key was reused with a different request fingerprint. */
    IDEMPOTENCY_KEY_REUSED(422, "urn:gateway:error:idempotency-key-reused", "Unprocessable Entity", false),

    /**
     * No payment exists for the requested id.
     *
     * <p>The contract defines no dedicated 404 URN, so this reuses {@code invalid-request} while
     * {@code gatewayErrorCode} stays the precise discriminator for the merchant.
     */
    PAYMENT_NOT_FOUND(404, "urn:gateway:error:invalid-request", "Not Found", false);

    /** Sentinel status for codes that are never rendered as a problem body. */
    private static final int NO_HTTP_PROBLEM = 0;

    private final int httpStatus;
    private final String typeUrn;
    private final String title;
    private final boolean retryable;

    GatewayErrorCode(int httpStatus, String typeUrn, String title, boolean retryable) {
        this.httpStatus = httpStatus;
        this.typeUrn = typeUrn;
        this.title = title;
        this.retryable = retryable;
    }

    /**
     * Decline codes only: no problem body is ever rendered for them, so they carry no HTTP mapping
     * by construction rather than by convention.
     */
    GatewayErrorCode(boolean retryable) {
        this(NO_HTTP_PROBLEM, null, null, retryable);
    }

    /** HTTP status to answer with when this code ends a request. */
    public int getHttpStatus() {
        return httpStatus;
    }

    /** Fixed contract URN for the RFC 7807 {@code type} field. */
    public String getTypeUrn() {
        return typeUrn;
    }

    /** Fixed human-readable {@code title} for the RFC 7807 body. */
    public String getTitle() {
        return title;
    }

    public boolean isRetryable() {
        return retryable;
    }

    /**
     * Whether this code has an HTTP problem representation at all. {@code false} only for decline
     * codes, which travel as a {@code 201} payment body and must never reach a problem response.
     */
    public boolean isProblemResponse() {
        return httpStatus != NO_HTTP_PROBLEM;
    }
}
