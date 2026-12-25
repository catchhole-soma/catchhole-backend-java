package org.monitoring.catchholebackend.domain.paymentreview.controller;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import lombok.RequiredArgsConstructor;
import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.paymentreview.service.PaymentRefundService;
import org.monitoring.catchholebackend.domain.paymentreview.service.PaymentRefundService.RefundResponse;
import org.monitoring.catchholebackend.global.common.response.CommonResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/payment-reviews/top-ups/{paymentId}/refund")
public class PaymentRefundController {
    private final PaymentRefundService refunds;

    public record RefundRequest(@NotNull @Positive Integer expectedAmount,
                                @NotNull @Positive BigDecimal expectedTokens) {}

    @GetMapping
    @Operation(operationId = "getPaymentReviewRefund", summary = "본인 결제 환불 가능액 및 처리 상태 조회")
    public ResponseEntity<CommonResponse<RefundResponse>> quote(
            @AuthenticationPrincipal MemberPrincipal member, @PathVariable String paymentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(CommonResponse.success(refunds.quote(member, paymentId)));
    }

    @PostMapping
    @Operation(operationId = "requestPaymentReviewRefund", summary = "본인 구매 잔여분 원결제 취소 요청")
    public ResponseEntity<CommonResponse<RefundResponse>> request(
            @AuthenticationPrincipal MemberPrincipal member, @PathVariable String paymentId,
            @Valid @RequestBody RefundRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(CommonResponse.success(refunds.request(member, paymentId,
                        request.expectedAmount(), request.expectedTokens())));
    }
}
