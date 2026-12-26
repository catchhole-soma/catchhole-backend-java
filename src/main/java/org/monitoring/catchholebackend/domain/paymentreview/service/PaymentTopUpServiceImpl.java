package org.monitoring.catchholebackend.domain.paymentreview.service;

import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenAccountRepository;
import org.monitoring.catchholebackend.domain.aitoken.service.AiTokenBalanceService;
import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.member.repository.MemberRepository;
import org.monitoring.catchholebackend.domain.member.type.MemberStatus;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient;
import org.monitoring.catchholebackend.domain.paymentreview.dto.request.PaymentTopUpRequest;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpConfirmResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpConfirmResponse.Status;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PurchaseConsent;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PurchaseConsentRepository;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpHistoryResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpOrderResponse;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;
import org.monitoring.catchholebackend.domain.paymentreview.exception.PaymentTopUpError;
import org.monitoring.catchholebackend.domain.paymentreview.mapper.PaymentReviewMapper;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentTopUpRepository;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.monitoring.catchholebackend.global.exception.AppException;
import org.monitoring.catchholebackend.global.exception.CommonErrorCode;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class PaymentTopUpServiceImpl implements PaymentTopUpService {
    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    private static final Pattern PAYMENT_ID = Pattern.compile("review-[0-9a-f]{32}");
    private static final int PAGE_SIZE = 20;
    private static final Map<String, Product> PRODUCTS = Map.of(
            "basic", new Product("기본 충전권", 2900, 4_000_000),
            "double", new Product("더블 충전권", 4900, 8_000_000));

    private final PaymentReviewService access;
    private final PaymentReviewProperties properties;
    private final PaymentTopUpRepository orders;
    private final PurchaseConsentRepository consents;
    private final PaymentRefundService refunds;
    private final MemberRepository members;
    private final AiTokenBalanceService balance;
    private final AiTokenAccountRepository accounts;
    private final PortOnePaymentClient portOne;
    private final PaymentReviewMapper mapper;
    private final TransactionTemplate transaction;
    private final EntityManager entityManager;

    @Override
    @Transactional
    public PaymentTopUpOrderResponse createTopUpOrder(MemberPrincipal viewer, PaymentTopUpRequest request) {
        requireAccess(viewer);
        if (!Boolean.TRUE.equals(request.acceptedTerms()) || request.requestId() == null) {
            throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        }
        Product product = PRODUCTS.get(request.productId());
        if (product == null) throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        var member = members.findByIdForUpdate(viewer.memberId())
                .orElseThrow(() -> new AppException(CommonErrorCode.AUTH_FORBIDDEN));
        if (member.getStatus() != MemberStatus.ACTIVE) throw new AppException(CommonErrorCode.AUTH_FORBIDDEN);
        // Serialize retries across API servers before checking the member-scoped request key.
        var page = access.getPage(viewer);
        if (!page.verifiedCheckout()) throw new AppException(PaymentTopUpError.PAYMENT_CHECKOUT_UNAVAILABLE);
        var previous = consents.findByMemberIdAndRequestId(viewer.memberId(), request.requestId());
        if (previous.isPresent()) {
            var consent = previous.get();
            if (!consent.getProductId().equals(request.productId())
                    || !consent.getConsentVersion().equals(request.consentVersion())) {
                throw new AppException(PaymentTopUpError.PAYMENT_CONSENT_MISMATCH);
            }
            return mapper.toOrderResponse(orders.findById(consent.getPaymentId()).orElseThrow());
        }
        if (!page.consentVersion().equals(request.consentVersion())) {
            throw new AppException(PaymentTopUpError.PAYMENT_CONSENT_MISMATCH);
        }
        var acceptedAt = now();
        var order = PaymentTopUp.order(viewer.memberId(), properties.getStoreId().trim(),
                properties.getCheckoutChannelKey().trim(), product.name(), product.amount(), product.tokens(), acceptedAt);
        var saved = orders.saveAndFlush(order);
        consents.save(new PurchaseConsent(saved, request, acceptedAt));
        return mapper.toOrderResponse(saved);
    }

    @Override
    public PaymentTopUpConfirmResponse confirmTopUp(MemberPrincipal viewer, String paymentId) {
        requireAccess(viewer);
        if (!PAYMENT_ID.matcher(paymentId).matches()) throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        var order = orders.findByPaymentIdAndMemberId(paymentId, viewer.memberId())
                .orElseThrow(() -> new AppException(CommonErrorCode.RESOURCE_NOT_FOUND));
        return new PaymentTopUpConfirmResponse(syncStatus(order));
    }

    @Override
    @Transactional
    public PaymentTopUpHistoryResponse getTopUpHistory(MemberPrincipal viewer, String cursor) {
        requireAccess(viewer);
        var before = toCursor(cursor);
        balance.lockAccountForMember(viewer.memberId());
        var rows = orders.findHistory(viewer.memberId(), before.paidAt(), before.id(), PageRequest.of(0, PAGE_SIZE + 1));
        var page = rows.subList(0, Math.min(rows.size(), PAGE_SIZE));
        String nextCursor = null;
        if (rows.size() > PAGE_SIZE) {
            var last = page.getLast();
            nextCursor = last.getPaidAt() + "," + last.getPaymentId();
        }
        return mapper.toTopUpHistoryResponse(page, nextCursor);
    }

    // Separate batches prevent old unpaid orders from starving cancellation checks.
    @Scheduled(fixedDelay = 30000)
    public void reconcilePendingOrders() {
        if (!properties.isLookupReady()) return;
        var now = now();
        var batch = PageRequest.of(0, 8);
        for (var order : orders.findByPaidAtIsNullAndNextCheckAtLessThanEqualOrderByNextCheckAt(now, batch)) {
            var auditTime = LocalDateTime.now();
            var next = order.getCreatedAt().isAfter(auditTime.minusDays(1)) ? now.plusMinutes(5) : now.plusHours(1);
            checkDueOrder(order, now, next);
        }
        for (var order : orders.findPaidForReconciliation(now, batch)) {
            checkDueOrder(order, now, now.plusHours(6));
        }
    }

    private void checkDueOrder(PaymentTopUp order, LocalDateTime now, LocalDateTime next) {
        // A single conditional update claims the due row and moves it into the future.
        // Compare against the database deadline, since the managed timestamp may have extra precision.
        if (!Boolean.TRUE.equals(transaction.execute(status -> orders.pushNextCheck(
                order.getPaymentId(), now, next, LocalDateTime.now()) == 1))) {
            return;
        }
        try {
            sync(order);
        } catch (AppException e) {
            // The next scheduled lookup retries without exposing the provider response.
        }
    }

    public boolean sync(PaymentTopUp snapshot) {
        return syncStatus(snapshot) != Status.PENDING;
    }

    private Status syncStatus(PaymentTopUp snapshot) {
        if (!properties.isLookupReady()) throw new AppException(PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE);
        var approval = portOne.lookup(snapshot.getPaymentId());
        if (approval.isEmpty()) return Status.PENDING;
        var receipt = approval.get();
        portOne.verify(snapshot, receipt);
        return transaction.execute(status -> {
            var member = snapshot.getMemberId() == null ? null
                    : members.findByIdForUpdate(snapshot.getMemberId()).orElse(null);
            // Lock the account without reconciling lots until the cached order has been refreshed.
            if (member != null) {
                accounts.findByMemberId(member.getId()).ifPresent(account -> {
                    entityManager.flush();
                    entityManager.refresh(account, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
                });
            }
            var order = orders.findById(snapshot.getPaymentId()).orElseThrow();
            // Refresh the snapshot after the member lock. Withdrawal may have cleared the owner.
            entityManager.refresh(order, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
            boolean lateApproval = order.getPaidAt() == null && order.getMemberId() == null;
            if (order.getPaidAt() == null) {
                if (receipt.paidAt() == null) {
                    order.markRefundReview();
                    return Status.REVIEW;
                }
                var approvedAt = receipt.paidAt().atZoneSameInstant(KOREA).toLocalDateTime();
                if (order.getMemberId() == null) {
                    order.credit(approvedAt);
                } else {
                    if (member == null || member.getStatus() != MemberStatus.ACTIVE) return Status.PENDING;
                    balance.creditTopUp(order, approvedAt);
                }
            }
            refunds.reconcile(receipt);
            if (lateApproval) refunds.enqueueLateApproval(order);
            if (order.isRefundReview()) return Status.REVIEW;
            if (order.getCancelledAmount() > 0) return Status.CANCELLED;
            if (order.getFrozenTokens().signum() > 0) return Status.PENDING;
            return Status.CREDITED;
        });
    }

    private void requireAccess(MemberPrincipal viewer) {
        if (!access.isAllowed(viewer)) throw new AppException(CommonErrorCode.AUTH_FORBIDDEN);
    }

    private static HistoryCursor toCursor(String cursor) {
        if (cursor == null) return new HistoryCursor(LocalDateTime.of(9999, 12, 31, 23, 59, 59), "");
        if (cursor.length() > 80) throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        var fields = cursor.split(",", -1);
        if (fields.length != 2 || !PAYMENT_ID.matcher(fields[1]).matches()) {
            throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        }
        try {
            var paidAt = LocalDateTime.parse(fields[0]);
            if (paidAt.getYear() < 1 || paidAt.getYear() > 9999) throw new DateTimeParseException("", fields[0], 0);
            return new HistoryCursor(paidAt, fields[1]);
        } catch (DateTimeParseException e) {
            throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        }
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(KOREA);
    }

    private record Product(String name, int amount, long tokens) {}
    private record HistoryCursor(LocalDateTime paidAt, String id) {}
}
