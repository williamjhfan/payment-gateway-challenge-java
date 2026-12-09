package com.example.gateway.controller;

import com.example.gateway.api.DefaultApi;
import com.example.gateway.api.model.PaymentRequest;
import com.example.gateway.api.model.PaymentResponse;
import com.example.gateway.domain.Payment;
import com.example.gateway.exception.InvalidRequestException;
import com.example.gateway.service.command.PaymentCommandService;
import com.example.gateway.service.query.PaymentQueryService;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP adapter for the generated {@link DefaultApi} contract.
 *
 * <p>Protocol translation only, and now literally so - each endpoint body is a single
 * delegation. Both the status decision table and the DTO mapping live in {@link PaymentApiMapper},
 * and problem responses live in {@code GlobalExceptionHandler}.
 *
 * <p>INV-1: {@link Payment} carries no PAN or CVV, and {@link PaymentResponse} cannot express them,
 * so nothing PCI-bearing can reach the wire from here.
 */
@RestController
public class PaymentController implements DefaultApi {

    private final PaymentCommandService commandService;
    private final PaymentQueryService queryService;
    private final PaymentApiMapper apiMapper;

    public PaymentController(PaymentCommandService commandService, PaymentQueryService queryService,
                             PaymentApiMapper apiMapper) {
        this.commandService = commandService;
        this.queryService = queryService;
        this.apiMapper = apiMapper;
    }

    @Override
    public ResponseEntity<PaymentResponse> postPayment(String idempotencyKey, PaymentRequest paymentRequest) {
        // INV-2: the header is mandatory (OpenAPI {@code required: true}), so Spring rejects a
        // request without it as MissingRequestHeaderException -> 400 INVALID_REQUEST before this
        // method is reached. Never generate a key here: a client that retries after a timeout must
        // replay its own key, because a server-invented key would authorize the payment a second
        // time - which is exactly the double charge idempotency exists to prevent.
        if (idempotencyKey.isBlank()) {
            // A blank header satisfies @RequestHeader(required = true) yet carries no key at all.
            // Without this guard every blank-key caller would share one slot in the store, so
            // unrelated merchants would collide with 409/422; refusing it is the honest answer.
            throw new InvalidRequestException();
        }

        return apiMapper.toHttpResponse(commandService.process(paymentRequest, idempotencyKey));
    }

    @Override
    public ResponseEntity<PaymentResponse> getPayment(UUID id) {
        // A miss surfaces as PaymentNotFoundException -> 404 via GlobalExceptionHandler.
        Payment payment = queryService.findById(id);
        return ResponseEntity.ok().body(apiMapper.toDto(payment));
    }
}
