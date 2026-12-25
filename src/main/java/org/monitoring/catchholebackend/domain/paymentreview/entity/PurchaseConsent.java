package org.monitoring.catchholebackend.domain.paymentreview.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.monitoring.catchholebackend.domain.paymentreview.dto.request.PaymentTopUpRequest;

@Entity
@Table(name = "payment_purchase_consents")
@Immutable
@Getter
@NoArgsConstructor
public class PurchaseConsent {
    @Id
    private String paymentId;
    private Long memberId;
    private UUID requestId;
    private String productId;
    private int amount;
    private String consentVersion;
    private LocalDateTime acceptedAt;

    public PurchaseConsent(PaymentTopUp order, PaymentTopUpRequest request, LocalDateTime acceptedAt) {
        paymentId = order.getPaymentId();
        memberId = order.getMemberId();
        requestId = request.requestId();
        productId = request.productId();
        amount = order.getAmount();
        consentVersion = request.consentVersion();
        this.acceptedAt = acceptedAt;
    }
}
