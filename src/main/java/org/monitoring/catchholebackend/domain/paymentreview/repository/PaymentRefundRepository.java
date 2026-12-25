package org.monitoring.catchholebackend.domain.paymentreview.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentRefund;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentRefund.Status;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRefundRepository extends JpaRepository<PaymentRefund, UUID> {
    Optional<PaymentRefund> findFirstByPaymentIdOrderByCreatedAtDesc(String paymentId);
    List<PaymentRefund> findByStatusAndNextCheckAtLessThanEqualOrderByNextCheckAt(
            Status status, LocalDateTime now, Pageable page);
}
