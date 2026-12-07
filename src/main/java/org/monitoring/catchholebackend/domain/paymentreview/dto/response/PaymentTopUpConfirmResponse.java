package org.monitoring.catchholebackend.domain.paymentreview.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "카드 승인 확인 결과", requiredProperties = "credited")
public record PaymentTopUpConfirmResponse(
        @Schema(description = "서버가 승인과 토큰 지급을 확인한 경우 true", example = "true") boolean credited
) {}
