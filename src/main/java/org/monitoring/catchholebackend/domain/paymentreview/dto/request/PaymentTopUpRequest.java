package org.monitoring.catchholebackend.domain.paymentreview.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

@Schema(description = "카드 충전권 주문 요청")
public record PaymentTopUpRequest(
        @Schema(description = "서버 상품 식별자", example = "basic")
        @NotBlank @Size(max = 20) String productId,
        @NotNull UUID requestId,
        @NotBlank @Size(max = 64) String consentVersion,
        @JsonDeserialize(using = ExplicitConsent.class)
        @NotNull @AssertTrue Boolean acceptedTerms
) {
    public static class ExplicitConsent extends ValueDeserializer<Boolean> {
        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) {
            return parser.currentToken() == JsonToken.VALUE_TRUE;
        }
    }
}
