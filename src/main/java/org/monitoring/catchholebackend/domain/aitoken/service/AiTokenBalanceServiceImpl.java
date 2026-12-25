package org.monitoring.catchholebackend.domain.aitoken.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenAccount;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenGrant;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenUsage;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenAccountRepository;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenGrantRepository;
import org.monitoring.catchholebackend.domain.aitoken.type.AiTokenGrantType;
import org.monitoring.catchholebackend.domain.member.repository.MemberRepository;
import org.monitoring.catchholebackend.domain.member.exception.MemberErrorCode;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentTopUpRepository;
import org.monitoring.catchholebackend.global.config.ai.AiTokenProperties;
import org.monitoring.catchholebackend.global.exception.AppException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class AiTokenBalanceServiceImpl implements AiTokenBalanceService {
    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");
    private final AiTokenAccountRepository accounts;
    private final AiTokenGrantRepository grants;
    private final MemberRepository members;
    private final PaymentTopUpRepository topUps;
    private final AiTokenProperties properties;

    @org.springframework.beans.factory.annotation.Autowired
    private EntityManager entityManager;

    @org.springframework.beans.factory.annotation.Autowired
    private org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties payments;

    @Override
    public AiTokenAccount lockAccountForMember(Long memberId) {
        return lockBalance(memberId).account();
    }

    @Override
    public void creditTopUp(PaymentTopUp order, LocalDateTime paidAt) {
        var balance = lockBalance(order.getMemberId());
        order.credit(paidAt);
        if (order.getExpiresAt().isAfter(balance.now())) {
            // A purchase repays measured usage. Existing reservations retain their backing until they close.
            var coveredOverdraft = balance.freeTotal().negate().max(BigDecimal.ZERO).min(order.available());
            order.settle(BigDecimal.ZERO, coveredOverdraft);
            balance.account().grant(order.getCreditedTokens());
        } else {
            order.expireAvailable(balance.now(), BigDecimal.ZERO);
        }
    }

    @Override
    public void reserveUsage(AiTokenUsage usage) {
        var balance = lockBalance(usage.getMember().getId());
        if (payments != null && payments.getShutdownAt() != null && !balance.now().isBefore(payments.getShutdownAt())) {
            throw new AppException(org.monitoring.catchholebackend.domain.aitoken.exception.AiTokenErrorCode.AI_TOKEN_QUOTA_EXHAUSTED);
        }
        BigDecimal paidAmount = usage.getReservedCharge().subtract(balance.freeAvailable()).max(BigDecimal.ZERO);
        var backing = balance.reservationBacking();
        balance.account().reserve(usage.getReservedCharge());
        for (var lot : balance.lots()) {
            if (paidAmount.signum() == 0) break;
            BigDecimal allocation = lot.available().subtract(backing.getOrDefault(lot.getPaymentId(), BigDecimal.ZERO)).min(paidAmount);
            if (allocation.signum() == 0) continue;
            lot.reserve(allocation);
            usage.getPaidReservations().put(lot.getPaymentId(), allocation);
            paidAmount = paidAmount.subtract(allocation);
        }
    }

    @Override
    public void settleUsage(AiTokenUsage usage, BigDecimal reserved) {
        var balance = lockBalance(usage.getMember().getId());
        var heldForPayment = usage.getPaidReservations();
        BigDecimal freeAvailable = balance.freeAvailable();
        BigDecimal reservedPaid = heldForPayment.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal reservedFree = reserved.subtract(reservedPaid);
        BigDecimal backedFree = reservedFree.min(balance.freeTotal().max(BigDecimal.ZERO));
        BigDecimal reserveShortfall = reservedFree.subtract(backedFree);
        BigDecimal remaining = usage.getChargedTokens().subtract(backedFree).subtract(freeAvailable).max(BigDecimal.ZERO);
        var backing = balance.reservationBacking();
        for (var lot : balance.lots()) {
            var paymentId = lot.getPaymentId();
            BigDecimal held = heldForPayment.getOrDefault(paymentId, BigDecimal.ZERO);
            BigDecimal spentFromHold = held.min(remaining);
            BigDecimal sharedHold = backing.getOrDefault(paymentId, BigDecimal.ZERO);
            BigDecimal spentFromBacking = sharedHold.min(reserveShortfall).min(remaining.subtract(spentFromHold));
            reserveShortfall = reserveShortfall.subtract(spentFromBacking);
            BigDecimal spentFromLot = spentFromHold.add(spentFromBacking);
            if (!lot.isRefundReview() && lot.getExpiresAt().isAfter(balance.now())) {
                BigDecimal unreserved = lot.available().subtract(sharedHold);
                spentFromLot = spentFromLot.add(unreserved.min(remaining.subtract(spentFromLot)));
            }
            if (held.signum() > 0 || spentFromLot.signum() > 0) lot.settle(held, spentFromLot);
            remaining = remaining.subtract(spentFromLot);
        }
        balance.account().settle(reserved, usage.getChargedTokens());
        heldForPayment.clear();
        balance.reconcilePaidLots();
    }

    @Override
    public void releaseUsage(AiTokenUsage usage) {
        var balance = lockBalance(usage.getMember().getId());
        for (var lot : balance.lots()) {
            BigDecimal held = usage.getPaidReservations().getOrDefault(lot.getPaymentId(), BigDecimal.ZERO);
            if (held.signum() > 0) lot.settle(held, BigDecimal.ZERO);
        }
        balance.account().release(usage.getReservedCharge());
        usage.getPaidReservations().clear();
        balance.reconcilePaidLots();
    }

    private LockedBalance lockBalance(Long memberId) {
        var account = accounts.findByMemberId(memberId).orElseGet(() -> createAccount(memberId));
        // All mutations of credited purchases follow the same account row lock.
        var lots = topUps.findByMemberIdAndPaidAtIsNotNullAndRemainingTokensGreaterThanOrderByExpiresAtAscPaymentIdAsc(
                memberId, BigDecimal.ZERO);
        // An HTTP request can retain lots from the previous transaction across a provider call.
        // Reload under the account lock before reconciling any lot, including other purchases.
        if (entityManager != null && !lots.isEmpty()) {
            entityManager.flush();
            entityManager.refresh(account);
            lots.forEach(entityManager::refresh);
        }
        var now = LocalDateTime.now(KOREA);
        if (payments != null && payments.getShutdownAt() != null && now.isAfter(payments.getShutdownAt())) {
            now = payments.getShutdownAt();
        }
        var balance = new LockedBalance(account, lots, now);
        balance.reconcilePaidLots();
        return balance;
    }

    private AiTokenAccount createAccount(Long memberId) {
        var member = members.findByIdForUpdate(memberId)
                .orElseThrow(() -> new AppException(MemberErrorCode.MEMBER_NOT_FOUND));
        return accounts.findByMemberId(memberId).orElseGet(() -> {
            long granted = properties.defaultGrant();
            var created = accounts.save(AiTokenAccount.create(member, granted));
            if (granted > 0) {
                grants.save(AiTokenGrant.create(member, granted, AiTokenGrantType.DEFAULT, "기본 사용자 최초 지급"));
            }
            return created;
        });
    }

    private record LockedBalance(AiTokenAccount account, List<PaymentTopUp> lots, LocalDateTime now) {
        void reconcilePaidLots() {
            var backing = reservationBacking();
            var measuredDebt = freeTotal().negate().max(BigDecimal.ZERO);
            for (var lot : lots) {
                var protectedForReservations = backing.getOrDefault(lot.getPaymentId(), BigDecimal.ZERO);
                if (lot.isRefundReview()) {
                    var freeze = lot.available().subtract(protectedForReservations);
                    lot.freeze(lot.getFrozenTokens().add(freeze));
                    account.changeFrozen(freeze);
                }
                var usedBeforeRelease = lot.available().subtract(protectedForReservations).min(measuredDebt);
                if (usedBeforeRelease.signum() > 0) {
                    lot.settle(BigDecimal.ZERO, usedBeforeRelease);
                    measuredDebt = measuredDebt.subtract(usedBeforeRelease);
                }
                BigDecimal expired = lot.expireAvailable(now, protectedForReservations);
                if (expired.signum() > 0) account.expire(expired);
            }
        }

        BigDecimal freeTotal() {
            var paid = lots.stream().map(PaymentTopUp::getRemainingTokens).reduce(BigDecimal.ZERO, BigDecimal::add);
            return account.getGrantedTokens().subtract(account.getUsedTokens()).subtract(paid);
        }

        Map<String, BigDecimal> reservationBacking() {
            var reservedPaid = lots.stream().map(PaymentTopUp::getReservedTokens).reduce(BigDecimal.ZERO, BigDecimal::add);
            var shortfall = account.getReservedTokens().subtract(reservedPaid).subtract(freeTotal().max(BigDecimal.ZERO));
            var backing = new HashMap<String, BigDecimal>();
            // An overage can use free tokens already promised to other work. Back that shortfall with paid lots in expiry order.
            for (var lot : lots) {
                if (shortfall.signum() <= 0) break;
                BigDecimal held = lot.available().min(shortfall);
                if (held.signum() == 0) continue;
                backing.put(lot.getPaymentId(), held);
                shortfall = shortfall.subtract(held);
            }
            return backing;
        }

        BigDecimal freeAvailable() {
            var paidAvailable = lots.stream().map(PaymentTopUp::available).reduce(BigDecimal.ZERO, BigDecimal::add);
            return account.remainingTokens().subtract(paidAvailable).max(BigDecimal.ZERO);
        }
    }
}
