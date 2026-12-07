package org.monitoring.catchholebackend.domain.paymentreview.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.monitoring.catchholebackend.domain.aitoken.service.AiTokenBalanceService;
import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.member.repository.MemberRepository;
import org.monitoring.catchholebackend.domain.member.type.MemberStatus;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient.PaidReceipt;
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
    private final MemberRepository members;
    private final AiTokenBalanceService balance;
    private final PortOnePaymentClient portOne;
    private final PaymentReviewMapper mapper;
    private final TransactionTemplate transaction;
    private final EntityManager entityManager;

    @Override
    @Transactional
    public PaymentTopUpOrderResponse createTopUpOrder(MemberPrincipal viewer, String productId) {
        requireAccess(viewer);
        requireCheckout();
        Product product = PRODUCTS.get(productId);
        if (product == null) throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        var member = members.findByIdForUpdate(viewer.memberId())
                .orElseThrow(() -> new AppException(CommonErrorCode.AUTH_FORBIDDEN));
        if (member.getStatus() != MemberStatus.ACTIVE) throw new AppException(CommonErrorCode.AUTH_FORBIDDEN);
        var order = PaymentTopUp.order(viewer.memberId(), properties.getStoreId().trim(),
                properties.getCheckoutChannelKey().trim(), product.name(), product.amount(), product.tokens(), now());
        return mapper.toOrderResponse(orders.save(order));
    }

    @Override
    public boolean confirmTopUp(MemberPrincipal viewer, String paymentId) {
        requireAccess(viewer);
        if (!PAYMENT_ID.matcher(paymentId).matches()) throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        var order = orders.findByPaymentIdAndMemberId(paymentId, viewer.memberId())
                .orElseThrow(() -> new AppException(CommonErrorCode.RESOURCE_NOT_FOUND));
        if (order.getPaidAt() != null) return true;
        requireCheckout();
        return confirmFromProvider(order);
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentTopUpHistoryResponse getTopUpHistory(MemberPrincipal viewer, String cursor) {
        requireAccess(viewer);
        var before = toCursor(cursor);
        var rows = orders.findHistory(viewer.memberId(), before.paidAt(), before.id(), PageRequest.of(0, PAGE_SIZE + 1));
        var page = rows.subList(0, Math.min(rows.size(), PAGE_SIZE));
        String nextCursor = null;
        if (rows.size() > PAGE_SIZE) {
            var last = page.getLast();
            nextCursor = last.getPaidAt() + "," + last.getPaymentId();
        }
        return mapper.toTopUpHistoryResponse(page, nextCursor, now());
    }

    // Recovers an approval even if the buyer closes the tab before the redirect.
    @Scheduled(fixedDelay = 30000)
    public void reconcilePendingOrders() {
        if (!properties.isEnabled() || !properties.isVerifiedCheckoutReady()) return;
        var now = now();
        for (var order : orders.findByPaidAtIsNullAndMemberIdIsNotNullAndNextCheckAtLessThanEqualOrderByNextCheckAt(
                now, PageRequest.of(0, 8))) {
            var auditTime = LocalDateTime.now();
            var next = order.getCreatedAt().isAfter(auditTime.minusDays(1)) ? now.plusMinutes(5) : now.plusHours(1);
            if (!Boolean.TRUE.equals(transaction.execute(status ->
                    orders.pushNextCheck(order.getPaymentId(), now, next, auditTime) == 1))) {
                continue;
            }
            try {
                confirmFromProvider(order);
            } catch (AppException e) {
                // The order remains pending; do not expose or store the raw provider response.
            }
        }
    }

    private boolean confirmFromProvider(PaymentTopUp snapshot) {
        var approval = portOne.lookupPaid(snapshot.getPaymentId());
        if (approval.isEmpty()) return false;
        var receipt = approval.get();
        verify(snapshot, receipt);
        return Boolean.TRUE.equals(transaction.execute(status -> {
            var member = members.findByIdForUpdate(snapshot.getMemberId()).orElse(null);
            if (member == null || member.getStatus() != MemberStatus.ACTIVE) return false;
            var order = orders.findByPaymentIdAndMemberId(snapshot.getPaymentId(), member.getId()).orElseThrow();
            // Open EntityManager in View may still hold the unpaid snapshot loaded before this lock.
            entityManager.refresh(order);
            if (order.getPaidAt() != null) return true;
            var account = balance.lockAccountForMember(member.getId());
            var approvedAt = receipt.paidAt().atZoneSameInstant(KOREA).toLocalDateTime();
            order.credit(approvedAt);
            var now = now();
            if (order.getExpiresAt().isAfter(now)) {
                var coveredOverdraft = account.outstandingTokens().min(order.available());
                order.settle(BigDecimal.ZERO, coveredOverdraft);
                account.grant(order.getCreditedTokens());
            } else {
                order.expireAvailable(now);
            }
            return true;
        }));
    }

    private void verify(PaymentTopUp expected, PaidReceipt receipt) {
        if (!expected.getPaymentId().equals(receipt.paymentId())
                || !expected.getStoreId().equals(receipt.storeId())
                || !expected.getChannelKey().equals(receipt.channelKey())
                || !"LIVE".equals(receipt.channelType()) || !"INICIS_V2".equals(receipt.provider())
                || !"V2".equals(receipt.version()) || !"KRW".equals(receipt.currency())
                || !"PaymentMethodCard".equals(receipt.method())
                || receipt.installments() < 0 || receipt.installments() > 1
                || receipt.total() != expected.getAmount() || receipt.paid() != expected.getAmount()
                || receipt.cancelled() != 0 || receipt.paidAt() == null
                || receipt.paidAt().isAfter(OffsetDateTime.now().plusMinutes(1))
                || receipt.paidAt().isBefore(expected.getCreatedAt().atZone(ZoneId.systemDefault())
                        .toOffsetDateTime().minusMinutes(1))) {
            throw new AppException(PaymentTopUpError.PAYMENT_RECEIPT_MISMATCH);
        }
    }

    private void requireAccess(MemberPrincipal viewer) {
        if (!access.isAllowed(viewer)) throw new AppException(CommonErrorCode.AUTH_FORBIDDEN);
    }

    private void requireCheckout() {
        if (!properties.isVerifiedCheckoutReady()) throw new AppException(PaymentTopUpError.PAYMENT_CHECKOUT_UNAVAILABLE);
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
