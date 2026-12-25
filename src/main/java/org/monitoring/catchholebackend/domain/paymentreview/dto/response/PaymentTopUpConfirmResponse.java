package org.monitoring.catchholebackend.domain.paymentreview.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "카드 승인 및 취소 확인 결과", requiredProperties = {"credited", "status"})
public record PaymentTopUpConfirmResponse(boolean credited, Status status) {
    public enum Status { CREDITED, PENDING, CANCELLED, REVIEW }

    public PaymentTopUpConfirmResponse(Status status) {
        this(status == Status.CREDITED, status);
    }
}
