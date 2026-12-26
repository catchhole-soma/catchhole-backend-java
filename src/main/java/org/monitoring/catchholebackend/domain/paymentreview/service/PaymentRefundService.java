package org.monitoring.catchholebackend.domain.paymentreview.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenAccount;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenAccountRepository;
import org.monitoring.catchholebackend.domain.aitoken.service.AiTokenBalanceService;
import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.member.repository.MemberRepository;
import org.monitoring.catchholebackend.domain.member.type.MemberStatus;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient.PaidReceipt;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentRefund;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentRefund.Status;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;
import org.monitoring.catchholebackend.domain.paymentreview.exception.PaymentTopUpError;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentRefundRepository;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentTopUpRepository;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.monitoring.catchholebackend.global.exception.AppException;
import org.monitoring.catchholebackend.global.exception.CommonErrorCode;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentRefundService {
    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    private final PaymentReviewService access;
    private final PaymentReviewProperties properties;
    private final PaymentTopUpRepository orders;
    private final PaymentRefundRepository refunds;
    private final MemberRepository members;
    private final AiTokenBalanceService balances;
    private final AiTokenAccountRepository accounts;
    private final PortOnePaymentClient portOne;
    private final TransactionTemplate transaction;
    private final EntityManager entities;

    public record RefundResponse(String paymentId, Status status, int amount, BigDecimal tokens,
                                 int cancelledAmount, BigDecimal recoveredTokens, UUID requestId) {}

    private record Locked(PaymentTopUp order, AiTokenAccount account, PaymentRefund latest) {
        boolean busy() {
            return account != null && account.getReservedTokens().signum() > 0;
        }

        void freeze(BigDecimal tokens) {
            if (account != null) account.changeFrozen(tokens.subtract(order.getFrozenTokens()));
            order.freeze(tokens);
        }

        RefundResponse response() {
            var status = latest == null ? Status.UNAVAILABLE : latest.getStatus();
            int amount = latest == null ? 0 : latest.getAmount();
            var tokens = latest == null ? BigDecimal.ZERO : latest.getTokens();
            if (order.isRefundReview()) {
                status = Status.REVIEW;
            } else if (status == Status.FAILED && order.refundableAmount() == 0) {
                status = Status.UNAVAILABLE;
                amount = 0;
                tokens = BigDecimal.ZERO;
            } else if (status != Status.PROCESSING && order.refundableAmount() > 0) {
                amount = order.refundableAmount();
                tokens = order.getRemainingTokens();
                if (busy()) status = Status.BUSY;
                else if (status != Status.FAILED) status = Status.AVAILABLE;
            }
            return new RefundResponse(order.getPaymentId(), status, amount, tokens,
                    order.getCancelledAmount(), order.getRecoveredTokens(), latest == null ? null : latest.getRequestId());
        }
    }

    // Both withdrawal steps run under the member lock. Keep the account lock until commit
    // so a concurrent settlement cannot change the lots after the final snapshot.
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordWithdrawal(Long memberId, LocalDateTime requestedAt) {
        accounts.findByMemberId(memberId);
        markOrders(memberId, requestedAt);
    }

    private List<PaymentTopUp> markOrders(Long memberId, LocalDateTime requestedAt) {
        var cutoff = requestedAt.atZone(ZoneId.systemDefault()).withZoneSameInstant(KOREA).toLocalDateTime();
        var purchases = orders.findByMemberIdOrderByPaymentId(memberId);
        entities.flush();
        for (var order : purchases) {
            entities.refresh(order, LockModeType.PESSIMISTIC_WRITE);
            order.recordWithdrawal(cutoff);
        }
        return purchases;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueWithdrawal(Long memberId, LocalDateTime requestedAt) {
        var account = accounts.findByMemberId(memberId).orElse(null);
        var purchases = markOrders(memberId, requestedAt);
        if (account != null && !purchases.isEmpty()) balances.lockAccountForMember(memberId);
        for (var order : purchases) {
            if (order.getPaidAt() != null) enqueueRemaining(order, account);
        }
        // The caller deletes the account through JDBC in this transaction.
        entities.flush();
    }

    // A verified payment can arrive after FK detachment. It was never credited to an account.
    void enqueueLateApproval(PaymentTopUp order) {
        if (order.getWithdrawalAt() == null) return;
        order.expireAvailable(LocalDateTime.now(KOREA), BigDecimal.ZERO);
        enqueueRemaining(order, null);
    }

    private void enqueueRemaining(PaymentTopUp order, AiTokenAccount account) {
        if (order.isRefundReview() || order.refundableAmount() == 0) return;
        if (order.getReservedTokens().signum() > 0 || (account != null && account.getReservedTokens().signum() > 0)) {
            order.markRefundReview();
            return;
        }
        var latest = refunds.findFirstByPaymentIdOrderByCreatedAtDesc(order.getPaymentId()).orElse(null);
        if (latest != null && latest.getStatus() == Status.PROCESSING) return;
        if (order.getFrozenTokens().signum() > 0) {
            order.markRefundReview();
            return;
        }
        var locked = new Locked(order, account, latest);
        enqueue(locked, locked.response());
    }

    private RefundResponse enqueue(Locked locked, RefundResponse quote) {
        locked.freeze(quote.tokens());
        var request = refunds.save(new PaymentRefund(locked.order(), quote.amount(), quote.tokens(), Status.PROCESSING));
        return new Locked(locked.order(), locked.account(), request).response();
    }

    public RefundResponse quote(MemberPrincipal viewer, String paymentId) {
        requireAccess(viewer);
        return transaction.execute(tx -> lock(paymentId, viewer.memberId()).response());
    }

    public RefundResponse request(MemberPrincipal viewer, String paymentId, int amount, BigDecimal tokens) {
        requireAccess(viewer);
        return submit(paymentId, viewer.memberId(), amount, tokens);
    }

    private void requireAccess(MemberPrincipal viewer) {
        if (!access.isAllowed(viewer)) throw new AppException(CommonErrorCode.AUTH_FORBIDDEN);
    }

    private RefundResponse submit(String paymentId, Long owner, int amount, BigDecimal tokens) {
        var response = transaction.execute(tx -> {
            var locked = lock(paymentId, owner);
            if (owner == null) locked.order().deferShutdown();
            var quote = locked.response();
            if (quote.status() != Status.AVAILABLE && quote.status() != Status.FAILED) return quote;
            if (owner != null && (amount != quote.amount() || tokens.compareTo(quote.tokens()) != 0)) {
                throw new AppException(PaymentTopUpError.PAYMENT_REFUND_QUOTE_CHANGED);
            }
            return enqueue(locked, quote);
        });
        if (response.status() != Status.PROCESSING) return response;
        process(paymentId, response.requestId());
        return transaction.execute(tx -> lock(paymentId, null).response());
    }

    private Locked lock(String paymentId, Long owner) {
        var order = orders.findById(paymentId).orElseThrow(() -> new AppException(CommonErrorCode.RESOURCE_NOT_FOUND));
        if (owner != null && !owner.equals(order.getMemberId())) throw new AppException(CommonErrorCode.RESOURCE_NOT_FOUND);
        var member = order.getMemberId() == null ? null : members.findByIdForUpdate(order.getMemberId()).orElse(null);
        if (owner != null && (member == null || member.getStatus() != MemberStatus.ACTIVE)) {
            throw new AppException(CommonErrorCode.AUTH_FORBIDDEN);
        }
        var account = member == null ? null : accounts.findByMemberId(member.getId()).orElse(null);
        // The same transaction may have just credited this order. Flush before refreshing both snapshots.
        entities.flush();
        if (account != null) entities.refresh(account, LockModeType.PESSIMISTIC_WRITE);
        entities.refresh(order, LockModeType.PESSIMISTIC_WRITE);
        if (order.getPaidAt() == null || (owner != null && !owner.equals(order.getMemberId()))) {
            throw new AppException(CommonErrorCode.RESOURCE_NOT_FOUND);
        }
        if (order.getMemberId() == null) {
            account = null;
            order.reviewOrphanedReservation();
        } else if (member != null) {
            account = balances.lockAccountForMember(member.getId());
        }
        var latest = refunds.findFirstByPaymentIdOrderByCreatedAtDesc(paymentId).orElse(null);
        if (latest != null) entities.refresh(latest);
        return new Locked(order, account, latest);
    }

    private void process(String paymentId, UUID requestId) {
        try {
            var pending = transaction.execute(tx -> {
                var locked = lock(paymentId, null);
                if (locked.order().isRefundReview()) return null;
                var latest = locked.latest();
                if (latest == null || !requestId.equals(latest.getRequestId()) || latest.getStatus() != Status.PROCESSING) {
                    return null;
                }
                latest.defer();
                return latest;
            });
            if (pending == null) return;
            var receipt = portOne.lookup(paymentId).orElseThrow(() -> new AppException(PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE));
            reconcile(receipt);
            if (receipt.cancellations().stream().anyMatch(c -> "REQUESTED".equals(c.status()))) return;
            if (receipt.cancelled() != receipt.total() - pending.getExpectedRemaining()) return;
            if (pending.getProviderId() != null) {
                boolean failed = receipt.cancellations().stream().anyMatch(c ->
                        pending.getProviderId().equals(c.id()) && c.amount() == pending.getAmount()
                                && "FAILED".equals(c.status()));
                if (failed) {
                    transaction.executeWithoutResult(tx -> failIfPending(lock(paymentId, null), requestId));
                }
                return;
            }
            var result = portOne.cancel(paymentId, requestId, pending.getAmount(), pending.getExpectedRemaining());
            transaction.executeWithoutResult(tx -> {
                var locked = lock(paymentId, null);
                if (!requestId.equals(locked.latest().getRequestId()) || locked.latest().getStatus() != Status.PROCESSING) return;
                locked.latest().identify(result.id());
                if ("FAILED".equals(result.status())) failIfPending(locked, requestId);
            });
            portOne.lookup(paymentId).ifPresent(this::reconcile);
        } catch (PortOnePaymentClient.CancellationRejected ex) {
            transaction.executeWithoutResult(tx -> failIfPending(lock(paymentId, null), requestId));
        } catch (AppException ex) {
            log.warn("환불 확인 대기 {}", ex.getResultCode().getCode());
        }
    }

    private void failIfPending(Locked locked, UUID requestId) {
        if (!requestId.equals(locked.latest().getRequestId()) || locked.latest().getStatus() != Status.PROCESSING) return;
        locked.latest().finish(Status.FAILED);
        if (locked.order().getWithdrawalAt() != null) locked.order().markRefundReview();
        locked.freeze(BigDecimal.ZERO);
    }

    public void reconcile(PaidReceipt receipt) {
        transaction.executeWithoutResult(tx -> {
            var locked = lock(receipt.paymentId(), null);
            var order = locked.order();
            portOne.verify(order, receipt);
            if (order.getPaidAt() == null || (receipt.paidAt() != null && java.time.Duration.between(
                    order.getPaidAt(), receipt.paidAt().atZoneSameInstant(KOREA).toLocalDateTime())
                    .abs().toNanos() >= 1000)) {
                throw new AppException(PaymentTopUpError.PAYMENT_RECEIPT_MISMATCH);
            }
            int cumulative = Math.toIntExact(receipt.cancelled());
            int delta = cumulative - order.getCancelledAmount();
            if (delta <= 0) return;
            var last = locked.latest();
            boolean pending = last != null && last.getStatus() == Status.PROCESSING;
            boolean exact = pending && delta == last.getAmount()
                    && receipt.cancellations().stream().anyMatch(c -> "SUCCEEDED".equals(c.status())
                    && c.amount() == delta && (last.getProviderId() != null
                            ? last.getProviderId().equals(c.id())
                            : PortOnePaymentClient.refundReason(last.getRequestId()).equals(c.reason())));
            var target = exact ? last.getTokens() : order.recoveryDelta(cumulative);
            boolean review = order.isRefundReview() || (pending && !exact)
                    || (!exact && locked.busy()) || target.compareTo(order.getRemainingTokens()) > 0;
            var recovered = review ? BigDecimal.ZERO : target;
            var result = review ? Status.REVIEW : Status.COMPLETED;
            if (pending) last.finish(result);
            if (!exact) refunds.save(new PaymentRefund(order, delta, recovered, result));
            if (!review) {
                locked.freeze(BigDecimal.ZERO);
                if (locked.account() != null) locked.account().expire(recovered);
            }
            order.recordCancellation(cumulative, recovered, review);
            if (review && locked.account() != null) balances.lockAccountForMember(order.getMemberId());
        });
    }

    @Scheduled(fixedDelay = 30000)
    public void recover() {
        if (properties.getPortOneApiSecret().isBlank()) return;
        var page = PageRequest.of(0, 8);
        for (var pending : refunds.findRecoverable(
                Status.PROCESSING, LocalDateTime.now(), page)) {
            process(pending.getPaymentId(), pending.getRequestId());
        }
        var shutdown = properties.getShutdownAt();
        if (shutdown != null && !shutdown.isAfter(LocalDateTime.now(KOREA))) {
            for (var id : orders.shutdownOrders(shutdown, LocalDateTime.now(), Status.FAILED, page)) {
                submit(id, null, 0, BigDecimal.ZERO);
            }
        }
    }
}
