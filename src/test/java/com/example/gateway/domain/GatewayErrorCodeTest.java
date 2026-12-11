package com.example.gateway.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.api.model.ProblemDetails;
import org.junit.jupiter.api.Test;

/**
 * Guards the error table that now lives inside {@link GatewayErrorCode}.
 *
 * <p>The enum owns the status, the {@code type} URN and the title, so a typo in a URN is no longer a
 * compile error anywhere - it would surface at runtime, when
 * {@code ProblemDetails.TypeEnum.fromValue} rejects the unknown value and the handler turns a
 * perfectly ordinary client error into a 500. This test moves that failure to build time.
 */
class GatewayErrorCodeTest {

    @Test
    void everyCodeEitherMapsToAContractedProblemOrCarriesNoHttpMappingAtAll() {
        for (GatewayErrorCode code : GatewayErrorCode.values()) {
            if (!code.isProblemResponse()) {
                // Decline codes: a 201 business outcome, so there is nothing to render.
                assertThat(code.getTypeUrn()).as("%s must have no type URN", code).isNull();
                assertThat(code.getTitle()).as("%s must have no title", code).isNull();
                continue;
            }

            assertThat(ProblemDetails.TypeEnum.fromValue(code.getTypeUrn()))
                    .as("%s must map to a URN the OpenAPI contract defines", code)
                    .isNotNull();
            assertThat(code.getHttpStatus())
                    .as("%s must be an error status", code)
                    .isBetween(400, 599);
            assertThat(code.getTitle())
                    .as("%s must carry the contracted title", code)
                    .isNotBlank();
        }
    }
}