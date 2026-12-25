package org.monitoring.catchholebackend.domain.paymentreview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenAccount;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenAccountRepository;
import org.monitoring.catchholebackend.domain.aitoken.service.AiTokenBalanceService;
import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.member.entity.Member;
import org.monitoring.catchholebackend.domain.member.repository.MemberRepository;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient.Cancellation;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient.PaidReceipt;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentRefund.Status;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentTopUpRepository;
import org.monitoring.catchholebackend.domain.paymentreview.service.PaymentRefundService;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.monitoring.catchholebackend.global.exception.AppException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class PaymentRefundIntegrationTest {
    @Autowired PaymentRefundService refunds;
    @Autowired javax.sql.DataSource dataSource;
    @Autowired PaymentTopUpRepository orders;
    @Autowired MemberRepository members;
    @Autowired AiTokenAccountRepository accounts;
    @Autowired AiTokenBalanceService balance;
    @Autowired PaymentReviewProperties properties;
    @MockitoBean PortOnePaymentClient portOne;
    private MemberPrincipal viewer;
    private PaymentTopUp order;
    private AiTokenAccount account;
    private String id;
    private final OffsetDateTime paid = OffsetDateTime.now(ZoneId.of("Asia/Seoul")).withNano(0);

    @BeforeEach
    void setup() {
        var member = members.saveAndFlush(Member.register("refund@example.com", "hash", null, "환불 회원"));
        viewer = MemberPrincipal.from(member);
        properties.setEnabled(true);
        properties.setMemberIds(Set.of(member.getId()));
        account = accounts.saveAndFlush(AiTokenAccount.create(member, 100));
        order = orders.save(PaymentTopUp.order(member.getId(), "store-test", "channel-key-test",
                "기본 충전권", 2900, 4_000_000, paid.toLocalDateTime()));
        balance.creditTopUp(order, paid.toLocalDateTime());
        id = order.getPaymentId();
    }

    private PaidReceipt receipt(int cancelled) {
        return receipt(cancelled, null);
    }

    private PaidReceipt receipt(int cancelled, String reason) {
        return new PaidReceipt(id, "store-test", "channel-key-test", "LIVE", "INICIS_V2", "V2", "KRW",
                "PaymentMethodCard", 0, 2900, 2900, cancelled, paid,
                cancelled == 0 ? List.of() : List.of(new Cancellation("cancel", "SUCCEEDED", cancelled, reason)));
    }

    @Test
    void shutdownFlagsDetachedReservationsWithoutFreezingOrCallingProvider() {
        order.reserve(BigDecimal.ONE);
        orders.flush();
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        jdbc.update("update payment_top_ups set member_id = null where payment_id = ?", id);
        properties.setPortOneApiSecret("synthetic-fixture");
        properties.setShutdownAt(paid.toLocalDateTime().minusMinutes(1));
        try {
            refunds.recover();
            assertThat(order.isRefundReview()).isTrue();
            assertThat(order.getFrozenTokens()).isZero();
            verifyNoInteractions(portOne);
        } finally {
            properties.setShutdownAt(null);
            properties.setPortOneApiSecret("");
        }
    }

    @Test
    void staleQuoteAndInFlightReservationsCannotCancel() {
        assertThatThrownBy(() -> refunds.request(viewer, id, 2900, BigDecimal.ONE)).isInstanceOf(AppException.class);
        account.reserve(1);
        assertThat(refunds.quote(viewer, id).status()).isEqualTo(Status.BUSY);
        verifyNoInteractions(portOne);
    }

    @Test
    void timeoutFreezesOnlyPaidTokensUntilConfirmedAndDuplicateIsHarmless() {
        when(portOne.lookup(id)).thenReturn(java.util.Optional.of(receipt(0)));
        when(portOne.cancel(eq(id), any(), eq(2900), eq(2900)))
                .thenThrow(new AppException(org.monitoring.catchholebackend.domain.paymentreview.exception.PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE));
        var request = refunds.request(viewer, id, 2900, BigDecimal.valueOf(4_000_000));
        assertThat(request.status()).isEqualTo(Status.PROCESSING);
        assertThat(account.remainingTokens()).isEqualByComparingTo("100");
        var confirmed = receipt(2900, PortOnePaymentClient.refundReason(request.requestId()));
        refunds.reconcile(confirmed);
        refunds.reconcile(confirmed);
        assertThat(refunds.quote(viewer, id).status()).isEqualTo(Status.COMPLETED);
        assertThat(account.remainingTokens()).isEqualByComparingTo("100");
        assertThat(order.getRecoveredTokens()).isEqualByComparingTo("4000000");
    }

    @Test
    void definitiveHttpRejectionReleasesFrozenTokens() {
        when(portOne.lookup(id)).thenReturn(java.util.Optional.of(receipt(0)));
        when(portOne.cancel(eq(id), any(), eq(2900), eq(2900)))
                .thenThrow(new PortOnePaymentClient.CancellationRejected());
        var failed = refunds.request(viewer, id, 2900, BigDecimal.valueOf(4_000_000));
        assertThat(failed.status()).isEqualTo(Status.FAILED);
        assertThat(account.remainingTokens()).isEqualByComparingTo("4000100");
    }

    @Test
    void confirmedFailureReleasesTokensAndAllowsRetry() {
        when(portOne.lookup(id)).thenReturn(java.util.Optional.of(receipt(0)));
        when(portOne.cancel(eq(id), any(), eq(2900), eq(2900)))
                .thenReturn(new Cancellation("failed", "FAILED", 2900));
        var failed = refunds.request(viewer, id, 2900, BigDecimal.valueOf(4_000_000));
        assertThat(failed.status()).isEqualTo(Status.FAILED);
        assertThat(account.remainingTokens()).isEqualByComparingTo("4000100");
        account.settle(BigDecimal.ZERO, BigDecimal.valueOf(4_000_100));
        assertThat(refunds.quote(viewer, id).status()).isEqualTo(Status.UNAVAILABLE);
    }

    @Test
    void unrelatedCancellationOfSameAmountRequiresReview() {
        when(portOne.lookup(id)).thenReturn(java.util.Optional.of(receipt(0)));
        when(portOne.cancel(eq(id), any(), eq(2900), eq(2900)))
                .thenThrow(new AppException(org.monitoring.catchholebackend.domain.paymentreview.exception.PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE));
        refunds.request(viewer, id, 2900, BigDecimal.valueOf(4_000_000));
        refunds.reconcile(receipt(2900, "external cancellation"));
        assertThat(refunds.quote(viewer, id).status()).isEqualTo(Status.REVIEW);
        assertThat(order.getRecoveredTokens()).isZero();
    }

    @Test
    void externalCumulativeCancellationUsesOnlyDeltaAndIgnoresOldEvents() {
        refunds.reconcile(receipt(1));
        refunds.reconcile(receipt(2));
        refunds.reconcile(receipt(1));
        assertThat(order.getRecoveredTokens()).isEqualByComparingTo("2758.63");
        assertThat(account.remainingTokens()).isEqualByComparingTo("3997341.37");
    }

    @Test
    void externalCancellationDuringReservationBlocksFurtherSpending() {
        account.reserve(1);
        refunds.reconcile(receipt(1));
        assertThat(refunds.quote(viewer, id).status()).isEqualTo(Status.REVIEW);
        assertThat(account.remainingTokens()).isEqualByComparingTo("99");
    }
}
