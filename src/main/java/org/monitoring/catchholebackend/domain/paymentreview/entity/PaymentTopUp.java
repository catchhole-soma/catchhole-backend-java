package org.monitoring.catchholebackend.domain.paymentreview.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.monitoring.catchholebackend.global.common.entity.BaseEntity;

@Entity
@Table(name = "payment_top_ups")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaymentTopUp extends BaseEntity {
    @Id
    @Column(name = "payment_id", length = 39)
    private String paymentId;
    private Long memberId;
    @Column(nullable = false, length = 100)
    private String storeId;
    @Column(nullable = false, length = 100)
    private String channelKey;
    @Column(nullable = false, length = 40)
    private String productName;
    @Column(nullable = false)
    private int amount;
    @Column(nullable = false)
    private long creditedTokens;
    @Column(nullable = false, precision = 22, scale = 2)
    private BigDecimal remainingTokens = BigDecimal.ZERO;
    @Column(nullable = false, precision = 22, scale = 2)
    private BigDecimal reservedTokens = BigDecimal.ZERO;
    @Column(nullable = false, precision = 22, scale = 2)
    private BigDecimal expiredTokens = BigDecimal.ZERO;
    @Column(nullable = false, precision = 22, scale = 2)
    private BigDecimal frozenTokens = BigDecimal.ZERO;
    @Column(nullable = false, precision = 22, scale = 2)
    private BigDecimal recoveredTokens = BigDecimal.ZERO;
    private int cancelledAmount;
    private boolean refundReview;
    private LocalDateTime nextShutdownCheckAt;
    private LocalDateTime paidAt;
    private LocalDateTime withdrawalAt;

    public void recordWithdrawal(LocalDateTime requestedAt) {
        if (withdrawalAt == null) withdrawalAt = requestedAt;
    }

    public void deferShutdown() {
        nextShutdownCheckAt = LocalDateTime.now().plusMinutes(1);
    }

    private LocalDateTime expiresAt;
    @Column(nullable = false)
    private LocalDateTime nextCheckAt;

    public static PaymentTopUp order(Long memberId, String storeId, String channelKey,
            String productName, int amount, long tokens, LocalDateTime now) {
        var order = new PaymentTopUp();
        order.paymentId = "review-" + UUID.randomUUID().toString().replace("-", "");
        order.memberId = memberId;
        order.storeId = storeId;
        order.channelKey = channelKey;
        order.productName = productName;
        order.amount = amount;
        order.creditedTokens = tokens;
        order.nextCheckAt = now.plusMinutes(5);
        return order;
    }

    public void credit(LocalDateTime paidAt) {
        this.paidAt = paidAt;
        this.expiresAt = paidAt.plusYears(1);
        this.remainingTokens = BigDecimal.valueOf(creditedTokens);
    }

    public BigDecimal available() {
        return remainingTokens.subtract(reservedTokens).subtract(frozenTokens);
    }

    public void markRefundReview() {
        refundReview = true;
    }

    public void reviewOrphanedReservation() {
        if (memberId == null && reservedTokens.signum() > 0) refundReview = true;
    }

    public void freeze(BigDecimal tokens) {
        frozenTokens = tokens;
    }

    public void recordCancellation(int cumulativeAmount, BigDecimal recovered, boolean review) {
        cancelledAmount = cumulativeAmount;
        recoveredTokens = recoveredTokens.add(recovered);
        remainingTokens = remainingTokens.subtract(recovered);
        refundReview = review;
    }

    public int refundableAmount() {
        int prorated = remainingTokens.multiply(BigDecimal.valueOf(amount))
                .divide(BigDecimal.valueOf(creditedTokens), 0, java.math.RoundingMode.CEILING).intValueExact();
        return Math.min(amount - cancelledAmount, prorated);
    }

    public BigDecimal recoveryDelta(int cumulativeAmount) {
        return BigDecimal.valueOf(creditedTokens).multiply(BigDecimal.valueOf(cumulativeAmount))
                .divide(BigDecimal.valueOf(amount), 2, java.math.RoundingMode.CEILING)
                .subtract(recoveredTokens).max(BigDecimal.ZERO);
    }

    public void reserve(BigDecimal amount) {
        reservedTokens = reservedTokens.add(amount);
    }

    public void settle(BigDecimal held, BigDecimal spent) {
        reservedTokens = reservedTokens.subtract(held);
        remainingTokens = remainingTokens.subtract(spent);
    }

    public BigDecimal expireAvailable(LocalDateTime now, BigDecimal backingForReservations) {
        if (withdrawalAt != null && withdrawalAt.isBefore(now)) now = withdrawalAt;
        if (expiresAt.isAfter(now)) return BigDecimal.ZERO;
        var expired = available().subtract(backingForReservations);
        remainingTokens = remainingTokens.subtract(expired);
        expiredTokens = expiredTokens.add(expired);
        return expired;
    }

}
