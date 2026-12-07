package org.monitoring.catchholebackend.domain.paymentreview.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "현재 회원의 확정 유료 충전 내역", requiredProperties = "topUps")
public record PaymentTopUpHistoryResponse(List<TopUp> topUps, String nextCursor) {
    @Schema(name = "PaymentReviewTopUp", description = "확정 유료 충전 한 건의 결제·사용기한 정보",
            requiredProperties = {"paymentId", "paidAt", "expiresAt", "productName", "amount", "creditedTokens", "expiredTokens"})
    public record TopUp(String paymentId, String paidAt, String expiresAt, String productName,
                        int amount, String creditedTokens, String expiredTokens) {}
}
