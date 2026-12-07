package org.monitoring.catchholebackend.domain.paymentreview.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "카드 결제창에 전달할 서버 주문",
        requiredProperties = {"paymentId", "storeId", "channelKey", "orderName", "amount"})
public record PaymentTopUpOrderResponse(
        @Schema(description = "서버가 발급한 주문번호", example = "review-0123456789abcdef0123456789abcdef")
        String paymentId, String storeId, String channelKey, String orderName,
        @Schema(description = "카드 결제 금액(KRW)", example = "2900") int amount
) {}
