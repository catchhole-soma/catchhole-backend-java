package org.monitoring.catchholebackend.domain.paymentreview.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "카드 충전권 주문 요청")
public record PaymentTopUpRequest(
        @Schema(description = "서버 상품 식별자", example = "basic")
        @NotBlank @Size(max = 20) String productId
) {}
