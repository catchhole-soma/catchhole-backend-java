package org.monitoring.catchholebackend.domain.paymentreview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Set;
import java.util.List;
import java.util.UUID;
import org.monitoring.catchholebackend.domain.analysis.entity.AnalysisJob;
import org.monitoring.catchholebackend.domain.analysis.repository.AnalysisJobRepository;
import org.monitoring.catchholebackend.domain.analysis.type.AnalysisJobType;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenAccount;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenUsage;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenAccountRepository;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenUsageRepository;
import org.monitoring.catchholebackend.domain.aitoken.service.AiTokenBalanceService;
import org.monitoring.catchholebackend.domain.aitoken.type.AiTokenPurpose;
import org.monitoring.catchholebackend.domain.aitoken.type.AiTokenUsageOutcome;
import org.monitoring.catchholebackend.domain.work.entity.Work;
import org.monitoring.catchholebackend.domain.work.repository.WorkRepository;
import org.monitoring.catchholebackend.domain.work.type.WorkGenre;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.monitoring.catchholebackend.domain.auth.token.JwtTokenProvider;
import org.monitoring.catchholebackend.domain.member.entity.Member;
import org.monitoring.catchholebackend.domain.member.repository.MemberRepository;
import org.monitoring.catchholebackend.domain.member.type.MemberRole;
import org.monitoring.catchholebackend.domain.member.type.MemberStatus;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient;
import org.monitoring.catchholebackend.domain.paymentreview.client.PortOnePaymentClient.PaidReceipt;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentTopUpRepository;
import org.monitoring.catchholebackend.domain.paymentreview.service.PaymentTopUpServiceImpl;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "springdoc.paths-to-exclude=/test/**")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@DisplayName("결제 심사 회원 권한과 법률 문서 HTTP 계약")
class PaymentReviewIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired MemberRepository members;
    @Autowired JwtTokenProvider tokens;
    @Autowired PaymentReviewProperties properties;
    @Autowired WorkRepository works;
    @Autowired AnalysisJobRepository jobs;
    @Autowired AiTokenAccountRepository accounts;
    @Autowired AiTokenUsageRepository usages;
    @Autowired JdbcTemplate jdbc;
    @Autowired PaymentTopUpRepository topUps;
    @Autowired PaymentTopUpServiceImpl topUpService;
    @Autowired AiTokenBalanceService balance;
    @MockitoBean PortOnePaymentClient portOne;
    Member reviewer;
    Member regular;
    String reviewerToken;
    String regularToken;

    @BeforeEach
    void setUp() {
        reviewer = members.saveAndFlush(Member.register("reviewer@example.com", "hash", null, "심사 회원"));
        regular = members.saveAndFlush(Member.register("regular@example.com", "hash", null, "일반 회원"));
        reviewerToken = tokens.generateAccessToken(reviewer);
        regularToken = tokens.generateAccessToken(regular);
        properties.setPublicEnabled(false);
        properties.setShutdownAt(null);
        properties.setEnabled(true);
        properties.setMemberIds(Set.of(reviewer.getId()));
        properties.setStoreId("store-test-fixture");
        properties.setChannelKey("channel-key-test-fixture");
        properties.setCheckoutEnabled(false);
        properties.setCheckoutChannelKey("");
        properties.setPortOneApiSecret("");
        properties.setWebhookSecret("");
    }

    @Test
    @DisplayName("비로그인과 위조 토큰으로 접근 여부 및 원문을 읽을 수 없다")
    void anonymousAndForgedTokensAreRejected() throws Exception {
        for (String endpoint : new String[] {"access", "page", "history"}) {
            mvc.perform(get("/api/v1/payment-reviews/" + endpoint)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/v1/payment-reviews/" + endpoint).header("Authorization", "Bearer forged"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    @DisplayName("일반 회원은 심사 회원 번호를 전달해도 접근 권한과 결제 자료를 얻지 못한다")
    void regularMemberCannotImpersonateReviewer() throws Exception {
        mvc.perform(get("/api/v1/payment-reviews/access").header("Authorization", "Bearer " + regularToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.allowed").value(false));
        mvc.perform(get("/api/v1/payment-reviews/page").param("memberId", reviewer.getId().toString())
                        .header("Authorization", "Bearer " + regularToken))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("AUTH_FORBIDDEN"))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    @DisplayName("심사 회원은 자기 계정의 확정 충전 내역을 조회할 수 있다")
    void historyTopUpsIsProtectedAndEmptyBeforePayment() throws Exception {
        mvc.perform(get("/api/v1/payment-reviews/history/top-ups")
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.topUps.length()").value(0));
        mvc.perform(get("/api/v1/payment-reviews/history/top-ups")
                        .header("Authorization", "Bearer " + regularToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("검증된 카드 결제만 한 번 지급되고 충전·차감·잔액에 동시에 반영된다")
    void verifiedPaymentCreatesOneTopUpAndUpdatesBalance() throws Exception {
        accounts.saveAndFlush(AiTokenAccount.create(reviewer, 0));
        activateCheckout();
        String id = placeBasicOrder();
        when(portOne.lookup(id)).thenReturn(Optional.of(receipt(id, "LIVE", 2900)));

        properties.setMemberIds(Set.of(reviewer.getId(), regular.getId()));
        mvc.perform(post("/api/v1/payment-reviews/top-ups/{id}/confirm", id)
                        .header("Authorization", "Bearer " + regularToken))
                .andExpect(status().isNotFound());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/v1/payment-reviews/top-ups/{id}/confirm", id)
                            .header("Authorization", "Bearer " + reviewerToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.credited").value(true));
        }
        org.mockito.Mockito.verify(portOne, org.mockito.Mockito.times(2)).lookup(id);
        var creditedOrder = topUps.findById(id).orElseThrow();
        assertThat(creditedOrder.getCreatedAt()).isNotNull();
        assertThat(creditedOrder.getUpdatedAt()).isNotNull();
        var debit = reserve(newHistoryJob(reviewer), AiTokenPurpose.SETTING_EXTRACTION);
        balance.reserveUsage(debit);
        debit.settle(200, 0, 50, AiTokenUsageOutcome.SUCCESS);
        balance.settleUsage(debit, debit.getReservedCharge());
        usages.saveAndFlush(debit);

        mvc.perform(get("/api/v1/payment-reviews/history/top-ups")
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.topUps.length()").value(1))
                .andExpect(jsonPath("$.data.topUps[0].amount").value(2900))
                .andExpect(jsonPath("$.data.topUps[0].productName").value("기본 충전권"))
                .andExpect(jsonPath("$.data.topUps[0].creditedTokens").value("4000000"));
        mvc.perform(get("/api/v1/payment-reviews/history")
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.remainingTokens").value("3999750"))
                .andExpect(jsonPath("$.data.debits[0].chargedTokens").value("250"));
        assertThat(topUps.findById(id).orElseThrow().getRemainingTokens()).isEqualByComparingTo("3999750");
    }

    @Test
    @DisplayName("먼저 들어온 승인 요청이 지급한 뒤에는 기존 영속성 컨텍스트로 중복 지급하지 않는다")
    void confirmationRefreshesAnOrderAlreadyCreditedByAnotherRequest() throws Exception {
        var account = accounts.saveAndFlush(AiTokenAccount.create(reviewer, 0));
        activateCheckout();
        String id = placeBasicOrder();
        var approved = receipt(id, "LIVE", 2900);
        var paidAt = approved.paidAt().atZoneSameInstant(ZoneId.of("Asia/Seoul")).toLocalDateTime();
        when(portOne.lookup(id)).thenAnswer(invocation -> {
            // Emulate a competing commit while the calling persistence context still has the unpaid order.
            jdbc.update("update payment_top_ups set paid_at = ?, expires_at = ?, remaining_tokens = ? where payment_id = ?",
                    paidAt, paidAt.plusYears(1), 4_000_000, id);
            account.grant(4_000_000);
            return Optional.of(approved);
        });

        mvc.perform(post("/api/v1/payment-reviews/top-ups/{id}/confirm", id)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.credited").value(true));
        assertThat(account.remainingTokens()).isEqualByComparingTo("4000000");
    }

    @Test
    @DisplayName("충전으로 정산한 초과 사용량은 구매분 만료가 지나도 다시 차감되지 않는다")
    void purchasedTokensCoverAnOverdraftOnlyOnce() throws Exception {
        var account = accounts.saveAndFlush(AiTokenAccount.create(reviewer, 1_000));
        account.reserve(1_000);
        account.settle(1_000, 1_100);
        activateCheckout();
        String id = placeBasicOrder();
        when(portOne.lookup(id)).thenReturn(Optional.of(receipt(id, "LIVE", 2900)));

        mvc.perform(post("/api/v1/payment-reviews/top-ups/{id}/confirm", id)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.credited").value(true));
        assertThat(account.remainingTokens()).isEqualByComparingTo("3999900");
        var order = topUps.findById(id).orElseThrow();
        assertThat(order.getRemainingTokens()).isEqualByComparingTo("3999900");

        ReflectionTestUtils.setField(order, "expiresAt", LocalDateTime.now(ZoneId.of("Asia/Seoul")).minusSeconds(1));
        balance.lockAccountForMember(reviewer.getId());
        account.grant(500);
        assertThat(account.remainingTokens()).isEqualByComparingTo("500");
        assertThat(order.getExpiredTokens()).isEqualByComparingTo("3999900");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("기존 무료 예약이 유료 충전에 기댄 경우 예약분만 사용하거나 소멸한다")
    void purchaseRetainsFundsForAnOutstandingReservation(boolean settleReservation) throws Exception {
        var account = accounts.saveAndFlush(AiTokenAccount.create(reviewer, 200));
        var job = newHistoryJob(reviewer);
        var first = AiTokenUsage.reserve(UUID.randomUUID(), job, AiTokenPurpose.SETTING_EXTRACTION, 1, "gpt-6-sol", 100);
        var pending = AiTokenUsage.reserve(UUID.randomUUID(), job, AiTokenPurpose.SETTING_EXTRACTION, 1, "gpt-6-sol", 100);
        balance.reserveUsage(first);
        balance.reserveUsage(pending);
        first.settle(250, 0, 0, AiTokenUsageOutcome.SUCCESS);
        balance.settleUsage(first, first.getReservedCharge());

        activateCheckout();
        String id = placeBasicOrder();
        when(portOne.lookup(id)).thenReturn(Optional.of(receipt(id, "LIVE", 2900)));
        mvc.perform(post("/api/v1/payment-reviews/top-ups/{id}/confirm", id)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.credited").value(true));
        var order = topUps.findById(id).orElseThrow();
        assertThat(order.getRemainingTokens()).isEqualByComparingTo("3999950");
        assertThat(account.remainingTokens()).isEqualByComparingTo("3999850");
        ReflectionTestUtils.setField(order, "expiresAt", LocalDateTime.now(ZoneId.of("Asia/Seoul")).minusSeconds(1));
        mvc.perform(get("/api/v1/payment-reviews/history/top-ups").header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.topUps[0].expiredTokens").value("3999850"));
        assertThat(account.remainingTokens()).isZero();

        if (settleReservation) {
            pending.settle(80, 0, 0, AiTokenUsageOutcome.SUCCESS);
            balance.settleUsage(pending, pending.getReservedCharge());
            assertThat(order.getExpiredTokens()).isEqualByComparingTo("3999870");
        } else {
            balance.releaseUsage(pending);
            assertThat(order.getExpiredTokens()).isEqualByComparingTo("3999950");
        }
        assertThat(account.remainingTokens()).isZero();
        account.grant(500);
        assertThat(account.remainingTokens()).isEqualByComparingTo("500");
    }

    @ParameterizedTest
    @ValueSource(longs = {150, 250})
    @DisplayName("유료 예약 해제 시 이미 측정한 초과 사용량을 배정하고 실제 미사용분만 소멸한다")
    void paidReleaseCoversMeasuredDebtBeforeExpiringUnusedTokens(long usedTokens) {
        var account = accounts.saveAndFlush(AiTokenAccount.create(reviewer, 0));
        var now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        var order = topUps.save(PaymentTopUp.order(reviewer.getId(), "store-test", "channel-key-test", "기본 충전권", 2900, 200, now));
        order.credit(now);
        account.grant(200);
        var job = newHistoryJob(reviewer);
        var first = AiTokenUsage.reserve(UUID.randomUUID(), job, AiTokenPurpose.SETTING_EXTRACTION, 1, "gpt-6-sol", 100);
        var pending = AiTokenUsage.reserve(UUID.randomUUID(), job, AiTokenPurpose.SETTING_EXTRACTION, 1, "gpt-6-sol", 100);
        balance.reserveUsage(first);
        balance.reserveUsage(pending);
        first.settle(usedTokens, 0, 0, AiTokenUsageOutcome.SUCCESS);
        balance.settleUsage(first, first.getReservedCharge());
        assertThat(order.getReservedTokens()).isEqualByComparingTo("100");
        ReflectionTestUtils.setField(order, "expiresAt", now.minusSeconds(1));

        balance.releaseUsage(pending);
        assertThat(order.getExpiredTokens()).isEqualByComparingTo(Long.toString(Math.max(200 - usedTokens, 0)));
        assertThat(order.getRemainingTokens()).isZero();
        account.grant(500);
        assertThat(account.remainingTokens()).isEqualByComparingTo(Long.toString(500 - Math.max(usedTokens - 200, 0)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("정산 직전에 해제된 무료분과 먼저 만료되는 구매분을 우선 차감한다")
    void settlementUsesReleasedFreeOrEarlierPurchaseBeforeItsPaidHold(boolean previouslyHeldFree) {
        var account = accounts.saveAndFlush(AiTokenAccount.create(reviewer, previouslyHeldFree ? 100 : 0));
        var now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        PaymentTopUp earlier = null;
        if (!previouslyHeldFree) {
            earlier = topUps.save(PaymentTopUp.order(reviewer.getId(), "store-test", "channel-key-test", "기본 충전권", 2900, 100, now.minusDays(1)));
            earlier.credit(now.minusDays(1));
            account.grant(100);
        }
        var later = topUps.save(PaymentTopUp.order(reviewer.getId(), "store-test", "channel-key-test", "기본 충전권", 2900, 100, now));
        later.credit(now);
        account.grant(100);
        var job = newHistoryJob(reviewer);
        var first = AiTokenUsage.reserve(UUID.randomUUID(), job, AiTokenPurpose.SETTING_EXTRACTION, 1, "gpt-6-sol", 100);
        var second = AiTokenUsage.reserve(UUID.randomUUID(), job, AiTokenPurpose.SETTING_EXTRACTION, 1, "gpt-6-sol", 100);
        balance.reserveUsage(first);
        balance.reserveUsage(second);
        assertThat(second.getPaidReservations()).containsOnlyKeys(later.getPaymentId());

        balance.releaseUsage(first);
        second.settle(100, 0, 0, AiTokenUsageOutcome.SUCCESS);
        balance.settleUsage(second, second.getReservedCharge());

        assertThat(later.getRemainingTokens()).isEqualByComparingTo("100");
        if (earlier != null) assertThat(earlier.getRemainingTokens()).isZero();
        assertThat(account.remainingTokens()).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("미확인 승인·테스트 채널·위변조 금액에 사용량을 지급하지 않는다")
    void unverifiedReceiptDoesNotCreateCredit() throws Exception {
        activateCheckout();
        String id = placeBasicOrder();
        org.mockito.Mockito.doCallRealMethod().when(portOne).verify(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        when(portOne.lookup(id)).thenReturn(Optional.empty())
                .thenReturn(Optional.of(receipt(id, "TEST", 2900)))
                .thenReturn(Optional.of(receipt(id, "LIVE", 2800)));
        mvc.perform(post("/api/v1/payment-reviews/top-ups/{id}/confirm", id)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.credited").value(false));
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/v1/payment-reviews/top-ups/{id}/confirm", id)
                            .header("Authorization", "Bearer " + reviewerToken))
                    .andExpect(status().isConflict());
        }
        assertThat(topUps.findById(id).orElseThrow().getPaidAt()).isNull();
        assertThat(accounts.findById(reviewer.getId())).isEmpty();
    }

    @Test
    @DisplayName("브라우저 복귀가 없어도 조회 시점이 된 주문을 복구하고 중복 지급하지 않는다")
    void recoversPaidOrderWhenBrowserDidNotReturn() throws Exception {
        activateCheckout();
        String id = placeBasicOrder();
        var order = topUps.findById(id).orElseThrow();
        var nextCheck = LocalDateTime.now(ZoneId.of("Asia/Seoul")).minusSeconds(1).withNano(123456789);
        ReflectionTestUtils.setField(order, "nextCheckAt", nextCheck);
        topUps.flush();
        when(portOne.lookup(id)).thenReturn(Optional.of(receipt(id, "LIVE", 2900)));

        topUpService.reconcilePendingOrders();
        topUpService.reconcilePendingOrders();

        verify(portOne).lookup(id);
        assertThat(order.getPaidAt()).isNotNull();
        assertThat(order.getRemainingTokens()).isEqualByComparingTo("4000000");
    }

    @Test
    @DisplayName("무료분과 만료가 빠른 유료분을 우선 예약하고, 만료된 예약의 미사용분은 소멸한다")
    void freeFirstThenEarliestExpiryAndUnusedHoldExpires() {
        var account = accounts.saveAndFlush(AiTokenAccount.create(reviewer, 100));
        var now = LocalDateTime.now(ZoneId.of("Asia/Seoul"));
        var early = topUps.save(PaymentTopUp.order(reviewer.getId(), "store-test", "channel-key-test", "기본 충전권", 2900, 200, now.minusMonths(11)));
        early.credit(now.minusMonths(11));
        var later = topUps.save(PaymentTopUp.order(reviewer.getId(), "store-test", "channel-key-test", "기본 충전권", 2900, 300, now));
        later.credit(now);
        topUps.flush();
        account.grant(500);
        var debit = reserve(newHistoryJob(reviewer), AiTokenPurpose.SETTING_EXTRACTION);
        balance.reserveUsage(debit);
        assertThat(debit.getPaidReservations()).hasSize(2);
        assertThat(debit.getPaidReservations().get(early.getPaymentId())).isEqualByComparingTo("200");
        assertThat(debit.getPaidReservations().get(later.getPaymentId())).isEqualByComparingTo("200");
        ReflectionTestUtils.setField(early, "expiresAt", now.minusSeconds(1));
        debit.settle(140, 0, 0, AiTokenUsageOutcome.SUCCESS);
        balance.settleUsage(debit, debit.getReservedCharge());
        assertThat(early.getRemainingTokens()).isZero();
        assertThat(early.getExpiredTokens()).isEqualByComparingTo("160");
        assertThat(later.getRemainingTokens()).isEqualByComparingTo("300");
        assertThat(account.remainingTokens()).isEqualByComparingTo("300");
    }

    @Test
    void publishedTermsGatePublicCheckoutAndConsentIsIdempotent() throws Exception {
        properties.setPublicEnabled(true);
        properties.setEnabled(false);
        mvc.perform(get("/api/v1/payment-reviews/terms")).andExpect(status().isNotFound());
        activateCheckout();
        mvc.perform(get("/api/v1/payment-reviews/terms"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.consentVersion").value("fixture-v1"));
        var auth = "Bearer " + regularToken;
        var secret = properties.getWebhookSecret();
        properties.setWebhookSecret("");
        mvc.perform(get("/api/v1/payment-reviews/access").header("Authorization", auth))
                .andExpect(jsonPath("$.data.purchaseAllowed").value(false));
        properties.setWebhookSecret(secret);
        mvc.perform(get("/api/v1/payment-reviews/page").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.ready").value(false))
                .andExpect(jsonPath("$.data.verifiedCheckout").value(true))
                .andExpect(jsonPath("$.data.terms").value("약관"))
                .andExpect(jsonPath("$.data.channelKey").value("channel-key-live-fixture"));
        String body = """
                {"productId":"basic","requestId":"%s","consentVersion":"fixture-v1","acceptedTerms":true}
                """.formatted(UUID.randomUUID());
        var endpoint = "/api/v1/payment-reviews/top-ups";
        for (String invalid : List.of(body.replace("true", "false"), body.replace("true", "null"), body.replace("true", "1"))) {
            mvc.perform(post(endpoint).header("Authorization", auth)
                    .contentType(MediaType.APPLICATION_JSON).content(invalid)).andExpect(status().isBadRequest());
        }
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(endpoint).header("Authorization", auth)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        }
        jdbc.update("insert into paid_terms (version, effective_at, purchase_conditions, terms, privacy) values (?, ?, ?, ?, ?)", "fixture-v2",
                LocalDateTime.now().minusHours(2), "변경 조건", "변경 약관", "개인정보");
        mvc.perform(post(endpoint).header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        mvc.perform(post(endpoint).header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(body.replace("fixture-v1", "fixture-v2")))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("select count(*) from payment_purchase_consents where member_id = ?",
                Integer.class, regular.getId())).isEqualTo(1);
        for (String invalid : List.of(body.replace("basic", "double"), body.replace("fixture-v1", "old"))) {
            mvc.perform(post(endpoint).header("Authorization", auth)
                    .contentType(MediaType.APPLICATION_JSON).content(invalid)).andExpect(status().isConflict());
        }
        properties.setPublicEnabled(false);
        properties.setCheckoutEnabled(false);
        mvc.perform(get("/api/v1/payment-reviews/access").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.historyAllowed").value(true))
                .andExpect(jsonPath("$.data.purchaseAllowed").value(false));
        mvc.perform(get("/api/v1/payment-reviews/history/top-ups").header("Authorization", auth))
                .andExpect(status().isOk());
        mvc.perform(post(endpoint).header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isServiceUnavailable());
    }

    @Test
    void recoversMissedCancellationAfterSalesClose() throws Exception {
        activateCheckout();
        String id = placeBasicOrder();
        var paid = receipt(id, "LIVE", 2900);
        when(portOne.lookup(id)).thenReturn(Optional.of(paid));
        mvc.perform(post("/api/v1/payment-reviews/top-ups/{id}/confirm", id)
                .header("Authorization", "Bearer " + reviewerToken)).andExpect(status().isOk());
        properties.setCheckoutEnabled(false);
        properties.setEnabled(false);
        var order = topUps.findById(id).orElseThrow();
        ReflectionTestUtils.setField(order, "nextCheckAt", LocalDateTime.now(ZoneId.of("Asia/Seoul")).minusMinutes(1).withNano(123456789));
        topUps.flush();
        when(portOne.lookup(id)).thenReturn(Optional.of(new PaidReceipt(id, paid.storeId(), paid.channelKey(),
                "LIVE", "INICIS_V2", "V2", "KRW", "PaymentMethodCard", 0, 2900, 0, 2900, paid.paidAt())));
        topUpService.reconcilePendingOrders();
        topUpService.reconcilePendingOrders();
        org.mockito.Mockito.verify(portOne, org.mockito.Mockito.times(2)).lookup(id);
        mvc.perform(post("/api/v1/payment-reviews/top-ups/{id}/confirm", id)
                .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.credited").value(false))
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));
        assertThat(order.getCancelledAmount()).isEqualTo(2900);
        assertThat(order.getRemainingTokens()).isZero();
    }

    private void activateCheckout() {
        jdbc.update("insert into paid_terms (version, effective_at, purchase_conditions, terms, privacy) values (?, ?, ?, ?, ?)", "fixture-v1",
                LocalDateTime.now().minusDays(1), "조건", "약관", "개인정보");
        properties.setCheckoutEnabled(true);
        properties.setCheckoutChannelKey("channel-key-live-fixture");
        properties.setPortOneApiSecret("synthetic-fixture");
        properties.setWebhookSecret("whsec_" + java.util.Base64.getEncoder().encodeToString(
                "local-test-webhook".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private String placeBasicOrder() throws Exception {
        var result = mvc.perform(post("/api/v1/payment-reviews/top-ups")
                        .header("Authorization", "Bearer " + reviewerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"productId":"basic","requestId":"%s","consentVersion":"fixture-v1","acceptedTerms":true}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.amount").value(2900))
                .andReturn();
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getResponse().getContentAsString())
                .path("data").path("paymentId").asText();
    }

    private PaidReceipt receipt(String id, String mode, int amount) {
        return new PaidReceipt(id, "store-test-fixture", "channel-key-live-fixture", mode,
                "INICIS_V2", "V2", "KRW", "PaymentMethodCard", 0, amount, amount, 0, OffsetDateTime.now());
    }

    @Test
    @DisplayName("거래내역은 현재 계정의 가용 잔액과 확정 차감만 반환한다")
    void historyShowsOnlyCurrentMembersSettledDebits() throws Exception {
        var job = newHistoryJob(reviewer);
        var account = AiTokenAccount.create(reviewer, 2_000_000);
        account.reserve(500);
        account.settle(500, 250);
        account.reserve(100);
        accounts.saveAndFlush(account);
        var debit = reserve(job, AiTokenPurpose.SETTING_EXTRACTION);
        debit.settle(200, 0, 50, AiTokenUsageOutcome.SUCCESS);
        usages.saveAndFlush(debit);
        usages.saveAndFlush(reserve(job, AiTokenPurpose.SETTING_EXTRACTION));
        var zeroDebit = reserve(job, AiTokenPurpose.SETTING_EXTRACTION);
        zeroDebit.settle(0, 0, 0, AiTokenUsageOutcome.SUCCESS);
        usages.saveAndFlush(zeroDebit);
        var otherDebit = reserve(newHistoryJob(regular), AiTokenPurpose.SETTING_EXTRACTION);
        otherDebit.settle(400, 0, 0, AiTokenUsageOutcome.SUCCESS);
        usages.saveAndFlush(otherDebit);

        mvc.perform(get("/api/v1/payment-reviews/history").param("memberId", regular.getId().toString())
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.remainingTokens").value("1999650"))
                .andExpect(jsonPath("$.data.debits.length()").value(1))
                .andExpect(jsonPath("$.data.debits[0].id").value(debit.getRequestId().toString()))
                .andExpect(jsonPath("$.data.debits[0].description").value("설정 추출"))
                .andExpect(jsonPath("$.data.debits[0].chargedTokens").value("250"))
                .andExpect(jsonPath("$.data.debits[0].usedAt").isNotEmpty())
                .andExpect(jsonPath("$.data.debits[0].modelName").doesNotExist())
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
    }

    @Test
    @DisplayName("허용되지 않은 회원은 거래내역을 조회할 수 없다")
    void regularMemberCannotReadHistory() throws Exception {
        mvc.perform(get("/api/v1/payment-reviews/history").param("memberId", reviewer.getId().toString())
                        .header("Authorization", "Bearer " + regularToken))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    @DisplayName("이용 시각이 같은 내역도 커서로 누락이나 중복 없이 조회한다")
    void historyPagesByDateAndId() throws Exception {
        var job = newHistoryJob(reviewer);
        for (int index = 0; index < 21; index++) {
            var debit = reserve(job, AiTokenPurpose.SETTING_EXTRACTION);
            debit.settle(10, 0, 0, AiTokenUsageOutcome.SUCCESS);
            usages.save(debit);
        }
        usages.flush();
        jdbc.update("update ai_token_usages set created_at = ? where member_id = ?",
                LocalDateTime.of(2026, 12, 4, 14, 30), reviewer.getId());

        var firstResult = mvc.perform(get("/api/v1/payment-reviews/history")
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.debits.length()").value(20))
                .andReturn();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var first = mapper.readTree(firstResult.getResponse().getContentAsString()).path("data");
        var cursor = first.path("nextCursor").asText();
        assertThat(cursor).isNotBlank();
        var secondResult = mvc.perform(get("/api/v1/payment-reviews/history").param("cursor", cursor)
                        .header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.debits.length()").value(1))
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist())
                .andReturn();
        var finalId = mapper.readTree(secondResult.getResponse().getContentAsString())
                .path("data").path("debits").get(0).path("id").asText();
        assertThat(first.path("debits").findValuesAsText("id")).doesNotContain(finalId);
    }

    @Test
    @DisplayName("잘못된 커서는 400으로 거절한다")
    void invalidHistoryCursorIsRejected() throws Exception {
        for (String cursor : new String[] {"invalid", "+999999999-12-04T14:00:00,00000000-0000-0000-0000-000000000000"}) {
            mvc.perform(get("/api/v1/payment-reviews/history").param("cursor", cursor)
                            .header("Authorization", "Bearer " + reviewerToken))
                    .andExpect(status().isBadRequest());
        }
    }

    private AnalysisJob newHistoryJob(Member member) {
        var work = works.save(Work.create(member, "거래내역 검증 작품", WorkGenre.FANTASY, null));
        return jobs.saveAndFlush(AnalysisJob.create(work, null, null, AnalysisJobType.SETTING_EXTRACTION));
    }

    private AiTokenUsage reserve(AnalysisJob job, AiTokenPurpose purpose) {
        return AiTokenUsage.reserve(UUID.randomUUID(), job, purpose, 1, "gpt-6-sol", 500);
    }

    @Test
    @DisplayName("허용 회원만 결제창 설정과 유료 약관을 받고 캐시는 금지된다")
    void reviewerReceivesPageAndNoStore() throws Exception {
        String withdrawalNotice = "계약내용을 받은 날부터 7일 이내에 청약철회할 수 있습니다. "
                + "충전 토큰이 그보다 늦게 지급된 경우에는 지급일부터 7일 이내에 청약철회할 수 있습니다.";
        mvc.perform(get("/api/v1/payment-reviews/access").header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.allowed").value(true));
        mvc.perform(get("/api/v1/payment-reviews/page").header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.storeId").value("store-test-fixture"))
                .andExpect(jsonPath("$.data.ready").value(true))
                .andExpect(jsonPath("$.data.purchaseConditions", containsString("400만")))
                .andExpect(jsonPath("$.data.purchaseConditions", containsString(withdrawalNotice)))
                .andExpect(jsonPath("$.data.purchaseConditions", containsString("기간이 끝나면 미사용 토큰은 소멸합니다.")))
                .andExpect(jsonPath("$.data.purchaseConditions", containsString("결제에 사용한 카드의 원결제 취소로만 처리합니다.")))
                .andExpect(jsonPath("$.data.purchaseConditions", not(containsString("별도 환불 방법"))))
                .andExpect(jsonPath("$.data.terms", containsString("제7조의2")))
                .andExpect(jsonPath("$.data.terms", containsString(withdrawalNotice)))
                .andExpect(jsonPath("$.data.terms", containsString("기간이 끝나면 미사용 토큰은 소멸합니다.")))
                .andExpect(jsonPath("$.data.terms", containsString("결제에 사용한 카드의 원결제 취소로만 처리합니다.")))
                .andExpect(jsonPath("$.data.terms", not(containsString("별도 환불 방법"))))
                .andExpect(jsonPath("$.data.privacy", containsString("유료 구매")))
                .andExpect(jsonPath("$.data.privacy", not(containsString("별도 계좌 환불"))));
    }

    @Test
    @DisplayName("허용 목록 제거와 기능 비활성은 기존 토큰의 다음 조회에도 즉시 적용된다")
    void revocationAndDisableRejectExistingToken() throws Exception {
        properties.setMemberIds(Set.of());
        mvc.perform(get("/api/v1/payment-reviews/page").header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());
        properties.setMemberIds(Set.of(reviewer.getId()));
        properties.setEnabled(false);
        mvc.perform(get("/api/v1/payment-reviews/access").header("Authorization", "Bearer " + reviewerToken))
                .andExpect(jsonPath("$.data.allowed").value(false));
        mvc.perform(get("/api/v1/payment-reviews/page").header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("관리자 권한만으로 심사 권한을 얻지 못한다")
    void administratorIsNotAutomaticallyAllowed() throws Exception {
        ReflectionTestUtils.setField(regular, "role", MemberRole.ADMIN);
        members.saveAndFlush(regular);
        mvc.perform(get("/api/v1/payment-reviews/page").header("Authorization", "Bearer " + tokens.generateAccessToken(regular)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("허용된 회원도 비활성화되면 기존 토큰으로 접근하지 못한다")
    void inactiveReviewerIsUnauthenticated() throws Exception {
        ReflectionTestUtils.setField(reviewer, "status", MemberStatus.SUSPENDED);
        members.saveAndFlush(reviewer);
        mvc.perform(get("/api/v1/payment-reviews/page").header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("기본 설정은 비공개이며 채널 미설정은 결제창을 준비 완료로 표시하지 않는다")
    void defaultsAreClosedAndMissingChannelIsNotReady() throws Exception {
        var defaults = new PaymentReviewProperties();
        assertThat(defaults.isEnabled()).isFalse();
        assertThat(defaults.getMemberIds()).isEmpty();
        properties.setChannelKey("");
        mvc.perform(get("/api/v1/payment-reviews/page").header("Authorization", "Bearer " + reviewerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.ready").value(false));
    }

    @Test
    @DisplayName("실제 OpenAPI에 인증과 403 및 응답 원문을 문서화하고 SDK 생성에 사용한다")
    void openApiContract() throws Exception {
        String document = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        var root = new com.fasterxml.jackson.databind.ObjectMapper().readTree(document);
        var operation = root.path("paths").path("/api/v1/payment-reviews/page").path("get");
        assertThat(operation.path("operationId").asText()).isEqualTo("getPaymentReviewPage");
        assertThat(operation.path("security").get(0).has("bearerAuth")).isTrue();
        assertThat(operation.path("responses").has("403")).isTrue();
        var confirmationResponses = root.path("paths").path("/api/v1/payment-reviews/top-ups/{paymentId}/confirm")
                .path("post").path("responses");
        for (String status : Set.of("200", "400", "401", "403", "404", "409", "503")) {
            assertThat(confirmationResponses.has(status)).as("confirmation HTTP %s", status).isTrue();
        }
        String output = System.getenv("PAYMENT_REVIEW_OPENAPI_OUTPUT");
        if (output != null) Files.writeString(Path.of(output), document);
    }
}
