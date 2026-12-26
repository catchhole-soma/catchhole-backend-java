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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenAccount;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenAccountRepository;
import org.monitoring.catchholebackend.domain.aitoken.service.AiTokenBalanceService;
import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.member.dto.request.MemberWithdrawalCreateRequest;
import org.monitoring.catchholebackend.domain.member.entity.Member;
import org.monitoring.catchholebackend.domain.member.service.MemberWithdrawalProcessor;
import org.monitoring.catchholebackend.domain.member.service.MemberWithdrawalService;
import org.monitoring.catchholebackend.domain.member.repository.MemberRepository;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient.Cancellation;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient.PaidReceipt;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentRefund.Status;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentRefundRepository;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentTopUpRepository;
import org.monitoring.catchholebackend.domain.paymentreview.service.PaymentRefundService;
import org.monitoring.catchholebackend.domain.paymentreview.service.PaymentTopUpServiceImpl;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.monitoring.catchholebackend.global.exception.AppException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("test")
class PaymentRefundConcurrencyTest {
    @Autowired PaymentRefundService refunds;
    @Autowired PaymentRefundRepository requests;
    @Autowired PaymentTopUpServiceImpl topUps;
    @Autowired MemberWithdrawalService withdrawal;
    @Autowired MemberWithdrawalProcessor processor;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder passwords;
    private final Set<String> detachedIds = new java.util.HashSet<>();
    @Autowired jakarta.persistence.EntityManagerFactory factory;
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

    @Autowired org.springframework.transaction.support.TransactionTemplate transaction;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @BeforeEach
    void prepare() {
        transaction.executeWithoutResult(tx -> setup());
    }

    @org.junit.jupiter.api.AfterEach
    void clean() {
        for (var paymentId : detachedIds) {
            jdbc.update("delete from payment_refunds where payment_id = ?", paymentId);
            jdbc.update("delete from payment_top_ups where payment_id = ?", paymentId);
        }
        jdbc.update("delete from member_withdrawal_requests where member_id = ?", viewer.memberId());
        properties.setShutdownAt(null);
        properties.setPortOneApiSecret("");
        jdbc.update("""
                delete from payment_refunds where payment_id in
                (select payment_id from payment_top_ups where member_id = ?)
                """, viewer.memberId());
        jdbc.update("delete from payment_top_ups where member_id = ?", viewer.memberId());
        jdbc.update("delete from ai_token_accounts where member_id = ?", viewer.memberId());
        members.deleteById(viewer.memberId());
    }

    void setup() {
        var member = members.saveAndFlush(Member.register("refund@example.com", passwords.encode("password123"), null, "환불 회원"));
        viewer = MemberPrincipal.from(member);
        properties.setEnabled(true);
        properties.setMemberIds(Set.of(member.getId()));
        account = accounts.saveAndFlush(AiTokenAccount.create(member, 100));
        order = orders.save(PaymentTopUp.order(member.getId(), "store-test", "channel-key-test",
                "기본 충전권", 2900, 4_000_000, paid.toLocalDateTime()));
        balance.creditTopUp(order, paid.toLocalDateTime());
        id = order.getPaymentId();
    }

    private void withdraw() {
        requestWithdrawal();
        finishWithdrawal();
    }

    private void requestWithdrawal() {
        if (Boolean.TRUE.equals(jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Boolean>)
                connection -> connection.getMetaData().getDatabaseProductName().equals("H2")))) {
            // H2 create-drop does not create the V127 scalar member_id foreign key.
            jdbc.execute("""
                    alter table payment_top_ups add constraint if not exists fk_test_topup_member
                    foreign key (member_id) references members(id) on delete set null
                    """);
        }
        orders.findByMemberIdOrderByPaymentId(viewer.memberId()).forEach(o -> detachedIds.add(o.getPaymentId()));
        var request = new MemberWithdrawalCreateRequest("password123", "회원 탈퇴");
        var first = withdrawal.requestWithdrawal(viewer.memberId(), request);
        assertThat(first.requestedAt().getNano() % 1_000).isZero();
        assertThat(withdrawal.requestWithdrawal(viewer.memberId(), request)).isEqualTo(first);
    }

    private void finishWithdrawal() {
        processor.processPendingRequests();
        processor.processPendingRequests();
        assertThat(members.findById(viewer.memberId())).isEmpty();
        assertThat(accounts.findById(viewer.memberId())).isEmpty();
        assertThat(orders.findById(id).orElseThrow().getMemberId()).isNull();
    }

    private PaymentTopUp purchase() {
        return orders.save(PaymentTopUp.order(viewer.memberId(), "store-test", "channel-key-test",
                "기본 충전권", 2900, 4_000_000, paid.toLocalDateTime()));
    }

    private PaidReceipt receipt(String paymentId, int cancelled, String reason) {
        return new PaidReceipt(paymentId, "store-test", "channel-key-test", "LIVE", "INICIS_V2", "V2", "KRW",
                "PaymentMethodCard", 0, 2900, 2900, cancelled, paid,
                cancelled == 0 ? List.of() : List.of(new Cancellation("cancel", "SUCCEEDED", cancelled, reason)));
    }

    @Test
    @DisplayName("탈퇴 시 무료분과 만료분을 제외하고 유효한 구매별 잔액을 환불 접수한다")
    void withdrawalQueuesEachUnexpiredLotAndExcludesFreeAndExpiredTokens() {
        var second = transaction.execute(tx -> {
            var full = purchase();
            balance.creditTopUp(full, paid.plusMinutes(1).toLocalDateTime());
            balance.creditTopUp(purchase(), paid.minusYears(2).toLocalDateTime());
            accounts.findByMemberId(viewer.memberId()).orElseThrow().settle(BigDecimal.ZERO, new BigDecimal("2000100.01"));
            return full.getPaymentId();
        });
        withdraw();
        var partial = requests.findFirstByPaymentIdOrderByCreatedAtDesc(id).orElseThrow();
        assertThat(partial.getStatus()).isEqualTo(Status.PROCESSING);
        assertThat(partial.getAmount()).isEqualTo(1450);
        assertThat(partial.getTokens()).isEqualByComparingTo("1999999.99");
        assertThat(requests.findFirstByPaymentIdOrderByCreatedAtDesc(second).orElseThrow().getAmount()).isEqualTo(2900);
        assertThat(requests.findAll()).hasSize(2);
        verifyNoInteractions(portOne);
    }

    private void makeDue() {
        jdbc.update("update payment_refunds set next_check_at = ? where payment_id = ?",
                java.time.LocalDateTime.now().minusDays(1), id);
    }

    @Test
    @DisplayName("검토 대상 주문이 복구 배치를 채워도 정상 환불을 처리한다")
    void reviewOrdersCannotStarveRecoveryBatch() {
        transaction.executeWithoutResult(tx -> {
            for (int i = 0; i < 8; i++) {
                var flagged = purchase();
                balance.creditTopUp(flagged, paid.toLocalDateTime());
                flagged.markRefundReview();
                requests.save(new org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentRefund(
                        flagged, 2900, BigDecimal.valueOf(4_000_000), Status.PROCESSING));
            }
        });
        withdraw();
        jdbc.update("update payment_refunds set next_check_at = ?", java.time.LocalDateTime.now().minusDays(2));
        makeDue();
        properties.setPortOneApiSecret("local-test");
        when(portOne.lookup(id)).thenReturn(java.util.Optional.empty());
        refunds.recover();
        verify(portOne).lookup(id);
        verifyNoMoreInteractions(portOne);
    }

    @Test
    @DisplayName("회원 삭제 후 취소 요청이 시간 초과되면 같은 요청 ID로 복구한다")
    void detachedPaymentRecoversWithSameRequestAfterTimeout() {
        withdraw();
        var request = requests.findFirstByPaymentIdOrderByCreatedAtDesc(id).orElseThrow();
        var key = request.getRequestId();
        properties.setPortOneApiSecret("local-test");
        when(portOne.lookup(id)).thenReturn(java.util.Optional.of(receipt(id, 0, null)));
        when(portOne.cancel(id, key, 2900, 2900)).thenThrow(new AppException(
                org.monitoring.catchholebackend.domain.paymentreview.exception.PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE));
        makeDue();
        refunds.recover();
        assertThat(requests.findById(key).orElseThrow().getStatus()).isEqualTo(Status.PROCESSING);
        when(portOne.lookup(id)).thenReturn(java.util.Optional.of(receipt(id, 2900, PortOnePaymentClient.refundReason(key))));
        makeDue();
        refunds.recover();
        refunds.recover();
        verify(portOne, times(1)).cancel(id, key, 2900, 2900);
        assertThat(requests.findById(key).orElseThrow().getStatus()).isEqualTo(Status.COMPLETED);
        assertThat(orders.findById(id).orElseThrow().getRemainingTokens()).isZero();
    }

    @Test
    @DisplayName("탈퇴 시 기존 환불 요청을 유지하고 미해결 예약은 검토 대상으로 표시한다")
    void withdrawalPreservesExistingRequestAndFlagsUnresolvedReservations() {
        when(portOne.lookup(id)).thenReturn(java.util.Optional.empty());
        var pending = refunds.request(viewer, id, 2900, BigDecimal.valueOf(4_000_000));
        var held = transaction.execute(tx -> {
            var lot = purchase();
            balance.creditTopUp(lot, paid.toLocalDateTime());
            lot.reserve(BigDecimal.ONE);
            accounts.findByMemberId(viewer.memberId()).orElseThrow().reserve(BigDecimal.ONE);
            return lot.getPaymentId();
        });
        withdraw();
        assertThat(requests.findAll()).hasSize(1);
        assertThat(requests.findById(pending.requestId()).orElseThrow().getStatus()).isEqualTo(Status.PROCESSING);
        assertThat(orders.findById(held).orElseThrow().isRefundReview()).isTrue();
        assertThat(orders.findById(id).orElseThrow().isRefundReview()).isTrue();
        properties.setPortOneApiSecret("local-test");
        makeDue();
        refunds.recover();
        verify(portOne, times(1)).lookup(id);
        verify(portOne, never()).cancel(any(), any(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("회원 삭제 후 승인된 주문은 이미 취소된 금액을 제외하고 한 번만 환불 접수한다")
    void approvalAfterDeletionQueuesOnlyUncancelledAmountOnce() {
        var pending = purchase();
        withdraw();
        properties.setPortOneApiSecret("local-test");
        properties.setStoreId("store-test");
        properties.setCheckoutChannelKey("channel-key-test");
        var paymentId = pending.getPaymentId();
        when(portOne.lookup(paymentId)).thenReturn(java.util.Optional.of(receipt(paymentId, 1, null)));
        topUps.sync(pending);
        topUps.sync(pending);
        var request = requests.findFirstByPaymentIdOrderByCreatedAtDesc(paymentId).orElseThrow();
        assertThat(request.getStatus()).isEqualTo(Status.PROCESSING);
        assertThat(request.getAmount()).isEqualTo(2899);
        assertThat(request.getTokens()).isEqualByComparingTo("3998620.68");
        assertThat(requests.findAll()).hasSize(3);
        verify(portOne, never()).cancel(any(), any(), anyInt(), anyInt());
    }

    @Test
    @DisplayName("파기 중 만료된 구매분은 탈퇴 시점 기준으로 환불하고 롤백 후 재시도해도 중복 접수하지 않는다")
    void expiryDuringPurgeDoesNotEraseEligibleBalanceAndRollbackDoesNotDuplicateRequests() {
        requestWithdrawal();
        var cutoff = orders.findById(id).orElseThrow().getWithdrawalAt();
        // Simulate a delayed purge that crosses the expiry boundary.
        jdbc.update("update payment_top_ups set withdrawal_at = ?, expires_at = ? where payment_id = ?",
                cutoff.minusHours(2), cutoff.minusHours(1), id);
        transaction.executeWithoutResult(tx -> {
            members.findByIdForUpdate(viewer.memberId()).orElseThrow();
            refunds.enqueueWithdrawal(viewer.memberId(), java.time.LocalDateTime.now());
            assertThat(requests.findAll()).hasSize(1);
            tx.setRollbackOnly();
        });
        assertThat(requests.findAll()).isEmpty();
        finishWithdrawal();
        assertThat(requests.findAll()).hasSize(1);
        assertThat(requests.findAll().getFirst().getAmount()).isEqualTo(2900);
        verifyNoInteractions(portOne);
    }

    @Test
    @DisplayName("전액 사용한 구매분은 탈퇴 시 환불을 접수하지 않는다")
    void fullyConsumedPaidLotDoesNotCreateRefund() {
        transaction.executeWithoutResult(tx -> accounts.findByMemberId(viewer.memberId()).orElseThrow()
                .settle(BigDecimal.ZERO, BigDecimal.valueOf(4_000_100)));
        withdraw();
        assertThat(requests.findAll()).isEmpty();
        assertThat(orders.findById(id).orElseThrow().getRemainingTokens()).isZero();
        verifyNoInteractions(portOne);
    }

    @Test
    @DisplayName("회원 삭제 후 취소가 확정 거절되면 수동 검토 대상으로 표시한다")
    void definitiveRejectionAfterDeletionIsVisibleForManualReview() {
        withdraw();
        properties.setPortOneApiSecret("local-test");
        when(portOne.lookup(id)).thenReturn(java.util.Optional.of(receipt(id, 0, null)));
        when(portOne.cancel(eq(id), any(), eq(2900), eq(2900)))
                .thenThrow(new PortOnePaymentClient.CancellationRejected());
        makeDue();
        refunds.recover();
        refunds.recover();
        assertThat(requests.findFirstByPaymentIdOrderByCreatedAtDesc(id).orElseThrow().getStatus()).isEqualTo(Status.FAILED);
        assertThat(orders.findById(id).orElseThrow().isRefundReview()).isTrue();
        verify(portOne, times(1)).cancel(eq(id), any(), eq(2900), eq(2900));
    }

    @Test
    @DisplayName("탈퇴 전에 조회한 승인은 회원 삭제 후 주문 상태를 다시 읽고 환불 접수한다")
    void approvalLoadedBeforeWithdrawalRefreshesDetachedOrderBeforeEnqueue() {
        var pending = purchase();
        var paymentId = pending.getPaymentId();
        properties.setPortOneApiSecret("local-test");
        properties.setStoreId("store-test");
        properties.setCheckoutChannelKey("channel-key-test");
        when(portOne.lookup(paymentId)).thenAnswer(call -> {
            withdraw();
            return java.util.Optional.of(receipt(paymentId, 0, null));
        });
        topUps.sync(pending);
        assertThat(requests.findFirstByPaymentIdOrderByCreatedAtDesc(paymentId).orElseThrow().getAmount()).isEqualTo(2900);
        assertThat(requests.findAll()).hasSize(2);
        verify(portOne, never()).cancel(any(), any(), anyInt(), anyInt());
    }

    @Test
    void staleOrderLoadedBeforeAccountLockSeesCommittedCancellation() throws Exception {
        var loaded = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        try {
            var future = transaction.execute(tx -> {
                members.findByIdForUpdate(viewer.memberId()).orElseThrow();
                accounts.findByMemberId(viewer.memberId()).orElseThrow();
                var quote = pool.submit(() -> transaction.execute(other -> {
                    orders.findById(id).orElseThrow();
                    loaded.countDown();
                    return refunds.quote(viewer, id);
                }));
                try {
                    assertThat(loaded.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                refunds.reconcile(new PaidReceipt(id, "store-test", "channel-key-test", "LIVE", "INICIS_V2", "V2", "KRW",
                        "PaymentMethodCard", 0, 2900, 2900, 1, paid,
                        List.of(new Cancellation("cancel", "SUCCEEDED", 1))));
                return quote;
            });
            var quote = future.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(quote.cancelledAmount()).isEqualTo(1);
            assertThat(quote.recoveredTokens()).isEqualByComparingTo("1379.32");
            assertThat(quote.tokens()).isEqualByComparingTo("3998620.68");
            assertThat(refunds.quote(viewer, id)).isEqualTo(quote);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(20)
    void openRequestRefreshesOtherLotAfterCancellationDuringProviderCall() {
        var second = transaction.execute(tx -> {
            var purchase = orders.save(PaymentTopUp.order(viewer.memberId(), "store-test", "channel-key-test",
                    "기본 충전권", 2900, 4_000_000, paid.toLocalDateTime()));
            balance.creditTopUp(purchase, paid.toLocalDateTime());
            return purchase.getPaymentId();
        });
        var initial = new PaidReceipt(id, "store-test", "channel-key-test", "LIVE", "INICIS_V2", "V2", "KRW",
                "PaymentMethodCard", 0, 2900, 2900, 0, paid, List.of());
        var external = new PaidReceipt(second, "store-test", "channel-key-test", "LIVE", "INICIS_V2", "V2", "KRW",
                "PaymentMethodCard", 0, 2900, 2900, 1, paid, List.of(new Cancellation("b", "SUCCEEDED", 1)));
        var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        var em = factory.createEntityManager();
        var holder = new org.springframework.orm.jpa.EntityManagerHolder(em);
        org.springframework.transaction.support.TransactionSynchronizationManager.bindResource(factory, holder);
        try {
            when(portOne.lookup(id)).thenReturn(java.util.Optional.of(initial));
            when(portOne.cancel(eq(id), any(), eq(2900), eq(2900))).thenAnswer(call -> {
                assertThat(em.contains(em.find(PaymentTopUp.class, second))).isTrue();
                pool.submit(() -> refunds.reconcile(external)).get(10, java.util.concurrent.TimeUnit.SECONDS);
                return new Cancellation("a", "FAILED", 2900);
            });
            assertThat(refunds.request(viewer, id, 2900, BigDecimal.valueOf(4_000_000)).status()).isEqualTo(Status.FAILED);
            var updated = refunds.quote(viewer, second);
            assertThat(updated.cancelledAmount()).isEqualTo(1);
            assertThat(updated.recoveredTokens()).isEqualByComparingTo("1379.32");
            assertThat(updated.tokens()).isEqualByComparingTo("3998620.68");
            refunds.reconcile(external);
            assertThat(refunds.quote(viewer, second)).isEqualTo(updated);
            BigDecimal remaining = transaction.execute(tx -> balance.lockAccountForMember(viewer.memberId()).remainingTokens());
            assertThat(remaining).isEqualByComparingTo("7998720.68");
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.unbindResource(factory);
            em.close();
            pool.shutdownNow();
        }
    }

    @Test
    void expiredPurchaseIsExcludedFromShutdownRefunds() {
        jdbc.update("update payment_top_ups set expires_at = ? where payment_id = ?", paid.minusDays(2).toLocalDateTime(), id);
        assertThat(refunds.quote(viewer, id).status()).isEqualTo(Status.UNAVAILABLE);
        var second = transaction.execute(tx -> {
            var purchase = orders.save(PaymentTopUp.order(viewer.memberId(), "store-test", "channel-key-test",
                    "기본 충전권", 2900, 4_000_000, paid.toLocalDateTime()));
            balance.creditTopUp(purchase, paid.toLocalDateTime());
            return purchase.getPaymentId();
        });
        properties.setShutdownAt(paid.toLocalDateTime());
        properties.setPortOneApiSecret("local-test");
        when(portOne.lookup(second)).thenReturn(java.util.Optional.empty());
        refunds.recover();
        assertThat(refunds.quote(viewer, second).status()).isEqualTo(Status.PROCESSING);
        assertThat(refunds.quote(viewer, id).status()).isEqualTo(Status.UNAVAILABLE);
    }
}
