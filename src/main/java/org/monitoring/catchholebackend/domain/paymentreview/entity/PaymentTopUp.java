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

@Entity
@Table(name = "payment_top_ups")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaymentTopUp {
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
    @Column(nullable = false)
    private LocalDateTime createdAt;
    private LocalDateTime paidAt;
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
        order.createdAt = now;
        order.nextCheckAt = now.plusMinutes(5);
        return order;
    }

    public void credit(LocalDateTime paidAt) {
        this.paidAt = paidAt;
        this.expiresAt = paidAt.plusYears(1);
        this.remainingTokens = BigDecimal.valueOf(creditedTokens);
    }

    public BigDecimal available() {
        return remainingTokens.subtract(reservedTokens);
    }

    public void reserve(BigDecimal amount) {
        reservedTokens = reservedTokens.add(amount);
    }

    public void settle(BigDecimal held, BigDecimal spent) {
        reservedTokens = reservedTokens.subtract(held);
        remainingTokens = remainingTokens.subtract(spent);
    }

    public BigDecimal expireAvailable(LocalDateTime now) {
        if (expiresAt.isAfter(now)) return BigDecimal.ZERO;
        var expired = available();
        remainingTokens = reservedTokens;
        expiredTokens = expiredTokens.add(expired);
        return expired;
    }

    public BigDecimal expiredAsOf(LocalDateTime now) {
        return expiresAt.isAfter(now) ? expiredTokens : expiredTokens.add(available());
    }
}
