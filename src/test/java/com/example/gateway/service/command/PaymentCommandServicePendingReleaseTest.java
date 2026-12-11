package com.example.gateway.service.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.example.gateway.api.model.PaymentRequest;
import com.example.gateway.api.model.PaymentSource;
import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.IdempotencyRecord;
import com.example.gateway.domain.Payment;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.observability.PaymentMetrics;
import com.example.gateway.repository.PaymentRepository;
import com.example.gateway.routing.PaymentProcessor;
import com.example.gateway.routing.ProcessorRequest;
import com.example.gateway.routing.ProcessorResult;
import com.example.gateway.routing.RoutingEngine;
import com.example.gateway.service.idempotency.IdempotencyService;
import com.example.gateway.service.idempotency.InMemoryIdempotencyStore;
import com.example.gateway.service.validation.PaymentRequestValidator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * The pending-slot safety net, proven against the real store instead of a mock.
 *
 * <p>{@code PaymentCommandServiceTest#unexpectedExceptionDuringSaveReleasesPendingLock} verifies
 * that {@code markCompleted} is <em>called</em>. This test verifies what that call actually buys:
 * the slot really leaves {@code PENDING}, and the merchant's retry replays the stored outcome
 * rather than collecting a {@code 409} until the TTL sweep. Only the idempotency pair is real here
 * - {@link IdempotencyService} over {@link InMemoryIdempotencyStore} - so the state machine that
 * causes (or prevents) the lockout is the production one.
 */
@ExtendWith(MockitoExtension.class)
class PaymentCommandServicePendingReleaseTest {

    private static final String KEY = "idem-resilience-1";
    private static final String MERCHANT_ACCOUNT = "merchant-a";
    private static final String PAN = "4242424242424242";

    @Mock
    private PaymentRequestValidator validator;

    @Mock
    private RoutingEngine routingEngine;

    @Mock
    private ProcessorInvoker processorInvoker;

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private PaymentProcessor processor;

    private final InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();

    private final IdempotencyService idempotencyService = new IdempotencyService(store);

    @Test
    void unexpectedFailureDuringSaveReleasesTheSlotAndTheRetryReplaysInsteadOfConflicting() {
        PaymentRequest request = paymentRequest();
        given(validator.validate(request)).willReturn(Optional.empty());
        given(routingEngine.select(MERCHANT_ACCOUNT)).willReturn(Optional.of(processor));
        given(processorInvoker.invoke(eq(processor), any(ProcessorRequest.class)))
                .willReturn(new ProcessorResult(PaymentStatus.AUTHORIZED, null, false, "auth-9"));
        given(paymentRepository.save(any(Payment.class)))
                .willThrow(new RuntimeException("DB Connection Lost"));

        PaymentCommandService service = service();
        assertThatThrownBy(() -> service.process(request, KEY))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("DB Connection Lost");

        // 1. The slot is COMPLETED - and permanent, because an UNKNOWN completion has no expiry.
        IdempotencyRecord slot = store.find(KEY).orElseThrow();
        assertThat(slot.state()).isEqualTo(IdempotencyRecord.State.COMPLETED);
        assertThat(slot.expiresAt()).isNull();
        assertThat(slot.storedResponse().status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(slot.storedResponse().gatewayErrorCode())
                .isEqualTo(GatewayErrorCode.GATEWAY_INTERNAL_ERROR);
        assertThat(slot.storedResponse().retryable()).isTrue();

        // 2. Not locked out: the same key + same request replays the stored UNKNOWN. A 409 here
        //    would mean the merchant is stuck until the sweep; a second processor call would mean
        //    a double charge.
        Payment replay = service.process(request, KEY);

        assertThat(replay.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(replay.gatewayErrorCode()).isEqualTo(GatewayErrorCode.GATEWAY_INTERNAL_ERROR);
        verify(paymentRepository, times(1)).save(any(Payment.class));
        verify(processorInvoker, times(1)).invoke(eq(processor), any(ProcessorRequest.class));
    }

    private PaymentCommandService service() {
        return new PaymentCommandService(new PaymentCommandDependencies(
                idempotencyService, validator, routingEngine, processorInvoker,
                paymentRepository, new PaymentMetrics(new SimpleMeterRegistry())));
    }

    private static PaymentRequest paymentRequest() {
        PaymentSource source = new PaymentSource();
        source.setType(PaymentSource.TypeEnum.CARD);
        source.setCardNumber(PAN);
        source.setCvv("123");
        source.setExpiryMonth(12);
        source.setExpiryYear(2030);

        PaymentRequest request = new PaymentRequest();
        request.setMerchantAccount(MERCHANT_ACCOUNT);
        request.setReferenceId("ref-1");
        request.setAmount(1000L);
        request.setCurrency("USD");
        request.setSource(source);
        return request;
    }
}