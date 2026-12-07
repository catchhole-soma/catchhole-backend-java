package org.monitoring.catchholebackend.domain.paymentreview.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(requiredProperties = "topUps")
public record PaymentTopUpHistoryResponse(List<TopUp> topUps, String nextCursor) {
    @Schema(name = "PaymentReviewTopUp",
            requiredProperties = {"paymentId", "paidAt", "expiresAt", "productName", "amount", "creditedTokens", "expiredTokens"})
    public record TopUp(String paymentId, String paidAt, String expiresAt, String productName,
                        int amount, String creditedTokens, String expiredTokens) {}
}
