package org.monitoring.catchholebackend.domain.paymentreview.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.monitoring.catchholebackend.global.common.entity.BaseEntity;

@Getter
@Entity
@Table(name = "payment_refunds")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaymentRefund extends BaseEntity {
    public enum Status { AVAILABLE, UNAVAILABLE, BUSY, PROCESSING, COMPLETED, REVIEW, FAILED }

    @Id
    private UUID requestId;
    private String paymentId;
    private int amount;
    private int expectedRemaining;
    private BigDecimal tokens;
    @Enumerated(EnumType.STRING)
    private Status status;
    private LocalDateTime nextCheckAt;
    private String providerId;

    public void identify(String providerId) {
        this.providerId = providerId;
    }

    public PaymentRefund(PaymentTopUp order, int amount, BigDecimal tokens, Status status) {
        requestId = UUID.randomUUID();
        paymentId = order.getPaymentId();
        expectedRemaining = order.getAmount() - order.getCancelledAmount();
        this.amount = amount;
        this.tokens = tokens;
        this.status = status;
        nextCheckAt = LocalDateTime.now().plusMinutes(1);
    }

    public void finish(Status result) {
        status = result;
    }

    public void defer() {
        nextCheckAt = LocalDateTime.now().plusMinutes(1);
    }
}
