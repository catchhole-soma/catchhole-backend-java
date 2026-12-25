package org.monitoring.catchholebackend.domain.paymentreview.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.monitoring.catchholebackend.global.exception.ResultCode;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum PaymentTopUpError implements ResultCode {
    PAYMENT_REFUND_QUOTE_CHANGED(HttpStatus.CONFLICT, "환불 가능액이 변경되었습니다. 다시 확인해 주세요."),
    PAYMENT_CONSENT_MISMATCH(HttpStatus.CONFLICT, "구매 조건 또는 주문 정보가 변경되었습니다."),
    PAYMENT_CHECKOUT_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "지금은 결제를 진행할 수 없습니다."),
    PAYMENT_LOOKUP_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "결제 결과를 확인하지 못했습니다."),
    PAYMENT_RECEIPT_MISMATCH(HttpStatus.CONFLICT, "주문과 결제 정보가 일치하지 않습니다.");

    private final HttpStatus status;
    private final String message;

    @Override
    public String getCode() {
        return name();
    }
}
