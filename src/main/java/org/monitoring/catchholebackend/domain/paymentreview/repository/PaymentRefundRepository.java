package org.monitoring.catchholebackend.domain.paymentreview.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentRefund;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentRefund.Status;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface PaymentRefundRepository extends JpaRepository<PaymentRefund, UUID> {
    Optional<PaymentRefund> findFirstByPaymentIdOrderByCreatedAtDesc(String paymentId);
    @Query("""
            select r from PaymentRefund r, PaymentTopUp o
            where o.paymentId = r.paymentId and o.refundReview = false
            and r.status = :status and r.nextCheckAt <= :now
            order by r.nextCheckAt, r.requestId
            """)
    List<PaymentRefund> findRecoverable(Status status, LocalDateTime now, Pageable page);
}
