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
class PaymentRefundConcurrencyTest {
    @Autowired PaymentRefundService refunds;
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
