package com.example.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.processor.BankSimulatorAdapter;
import com.example.gateway.routing.ProcessorResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * GATE 1 - proves the technical metrics are tagged with the <em>real</em> HTTP status and that the
 * business metrics still fire on the same request.
 *
 * <p>The processor is mocked so the test needs no bank simulator and can live in the default
 * {@code mvn verify} run; the real downstream is covered by {@code PaymentE2ETest} ({@code @Tag("e2e")}).
 *
 * <p>This class shares its cached Spring context - and therefore its {@link MeterRegistry} - with
 * {@code LoggingOutputGateTest}, which sends a payment of its own. Assertions are therefore written
 * as deltas: "the counter moved by exactly one" is the property under test, and it holds no matter
 * which class runs first.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ObservabilityMetricsGateTest {

    private static final String VALID_BODY = """
            {"merchantAccount":"merchant-a","referenceId":"metrics-ref","amount":1000,"currency":"USD",
             "source":{"type":"card","cardNumber":"4242424242424291","cvv":"123",
                       "expiryMonth":12,"expiryYear":2030}}
            """;

    /** Missing the required {@code source} object: rejected by OpenAPI validation, never routed. */
    private static final String INVALID_BODY = """
            {"merchantAccount":"merchant-a","referenceId":"metrics-ref","amount":1000,"currency":"USD"}
            """;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    @MockBean
    private BankSimulatorAdapter bankSimulatorAdapter;

    @Test
    void technicalAndBusinessMetricsAreRecordedWithCorrectTags() {
        given(bankSimulatorAdapter.authorize(any()))
                .willReturn(new ProcessorResult(PaymentStatus.AUTHORIZED, null, false, "auth-metrics"));

        // Snapshot before acting: this class shares its cached Spring context - and therefore its
        // MeterRegistry - with LoggingOutputGateTest, which sends its own payment. Absolute values
        // would then depend on test order; deltas are what actually prove "one request, one count".
        double requests201Before = count("payment.api.requests", "method", "POST", "http_status", "201");
        double requests400Before = count("payment.api.requests", "method", "POST", "http_status", "400");
        double durationsBefore = timerCount("payment.api.duration");
        double authorizedBefore = count("payment.outcome", "status", "AUTHORIZED");
        double absentBefore = count("payment.idempotency.events", "result", "ABSENT");

        ResponseEntity<String> authorized = post(VALID_BODY);
        assertThat(authorized.getStatusCode().value()).isEqualTo(201);

        ResponseEntity<String> rejected = post(INVALID_BODY);
        assertThat(rejected.getStatusCode().value()).isEqualTo(400);

        // --- technical metrics: the tag carries the status the CLIENT received ---
        assertThat(count("payment.api.requests", "method", "POST", "http_status", "201") - requests201Before)
                .as("one 201 response increments payment.api.requests exactly once")
                .isEqualTo(1.0);
        assertThat(count("payment.api.requests", "method", "POST", "http_status", "400") - requests400Before)
                .as("one 400 response increments payment.api.requests exactly once")
                .isEqualTo(1.0);
        assertThat(timerCount("payment.api.duration") - durationsBefore)
                .as("payment.api.duration must be recorded for both calls")
                .isGreaterThanOrEqualTo(2.0);

        // --- business metrics, written by PaymentCommandService ---
        assertThat(count("payment.outcome", "status", "AUTHORIZED") - authorizedBefore)
                .as("the authorized payment increments payment.outcome exactly once")
                .isEqualTo(1.0);
        assertThat(count("payment.idempotency.events", "result", "ABSENT") - absentBefore)
                .as("a fresh key records exactly one ABSENT idempotency event")
                .isEqualTo(1.0);
    }

    /**
     * Reads a counter, treating "meter not created yet" as zero so the assertions can compare
     * before/after values instead of assuming an empty registry.
     */
    private double count(String name, String... tags) {
        Counter counter = meterRegistry.find(name).tags(tags).counter();
        return counter == null ? 0.0 : counter.count();
    }

    /** Sums the recorded samples across every timer instance registered under {@code name}. */
    private double timerCount(String name) {
        return meterRegistry.find(name).timers().stream()
                .mapToDouble(Timer::count)
                .sum();
    }

    private ResponseEntity<String> post(String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", "metrics-" + UUID.randomUUID());
        return restTemplate.exchange("/v1/payments", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }
}
