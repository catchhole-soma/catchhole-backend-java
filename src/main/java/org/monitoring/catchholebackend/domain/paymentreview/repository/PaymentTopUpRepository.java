package org.monitoring.catchholebackend.domain.paymentreview.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface PaymentTopUpRepository extends JpaRepository<PaymentTopUp, String> {
    List<PaymentTopUp> findByMemberIdOrderByPaymentId(Long memberId);

    boolean existsByMemberId(Long memberId);

    @Query("""
            select o.paymentId from PaymentTopUp o
            where o.paidAt is not null and o.remainingTokens > 0 and o.expiresAt > :shutdown
            and (o.nextShutdownCheckAt is null or o.nextShutdownCheckAt <= :now)
            and o.refundReview = false and o.frozenTokens = 0
            and not exists (select r from PaymentRefund r where r.paymentId = o.paymentId and r.status = :failed)
            order by o.paymentId
            """)
    List<String> shutdownOrders(LocalDateTime shutdown, LocalDateTime now,
            org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentRefund.Status failed, Pageable page);

    Optional<PaymentTopUp> findByPaymentIdAndMemberId(String paymentId, Long memberId);

    List<PaymentTopUp> findByMemberIdAndPaidAtIsNotNullAndRemainingTokensGreaterThanOrderByExpiresAtAscPaymentIdAsc(
            Long memberId, BigDecimal remainingTokens);

    @Query("""
            select topUp from PaymentTopUp topUp
            where topUp.memberId = :memberId and topUp.paidAt is not null
            and (topUp.paidAt < :before or (topUp.paidAt = :before and topUp.paymentId < :beforeId))
            order by topUp.paidAt desc, topUp.paymentId desc
            """)
    List<PaymentTopUp> findHistory(Long memberId, LocalDateTime before, String beforeId, Pageable page);

    List<PaymentTopUp> findByPaidAtIsNullAndNextCheckAtLessThanEqualOrderByNextCheckAt(
            LocalDateTime now, Pageable page);

    @Query("""
            select o from PaymentTopUp o
            where o.paidAt is not null and o.cancelledAmount < o.amount and o.nextCheckAt <= :now
            order by o.nextCheckAt, o.paymentId
            """)
    List<PaymentTopUp> findPaidForReconciliation(LocalDateTime now, Pageable page);

    @Modifying
    @Query("""
            update PaymentTopUp o set o.nextCheckAt = :next, o.updatedAt = :updatedAt
            where o.paymentId = :paymentId and o.nextCheckAt <= :now
            """)
    int pushNextCheck(String paymentId, LocalDateTime now, LocalDateTime next, LocalDateTime updatedAt);
}
