package org.monitoring.catchholebackend.domain.aitoken.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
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

    @Override
    public AiTokenAccount lockAccountForMember(Long memberId) {
        return lockBalance(memberId).account();
    }

    @Override
    public void reserveUsage(AiTokenUsage usage) {
        var balance = lockBalance(usage.getMember().getId());
        BigDecimal paidAmount = usage.getReservedCharge().subtract(balance.freeAvailable()).max(BigDecimal.ZERO);
        balance.account().reserve(usage.getReservedCharge());
        for (var lot : balance.lots()) {
            if (paidAmount.signum() == 0) break;
            BigDecimal allocation = lot.available().min(paidAmount);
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
        BigDecimal remaining = usage.getChargedTokens().subtract(reservedFree).max(BigDecimal.ZERO);
        for (var lot : balance.lots()) {
            BigDecimal held = heldForPayment.getOrDefault(lot.getPaymentId(), BigDecimal.ZERO);
            if (held.signum() == 0) continue;
            BigDecimal spent = held.min(remaining);
            lot.settle(held, spent);
            remaining = remaining.subtract(spent);
        }
        remaining = remaining.subtract(freeAvailable).max(BigDecimal.ZERO);
        for (var lot : balance.lots()) {
            if (remaining.signum() == 0) break;
            if (!lot.getExpiresAt().isAfter(balance.now())) continue;
            BigDecimal spent = lot.available().min(remaining);
            lot.settle(BigDecimal.ZERO, spent);
            remaining = remaining.subtract(spent);
        }
        balance.account().settle(reserved, usage.getChargedTokens());
        heldForPayment.clear();
        balance.expire();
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
        balance.expire();
    }

    private LockedBalance lockBalance(Long memberId) {
        var account = accounts.findByMemberId(memberId).orElseGet(() -> createAccount(memberId));
        // All mutations of credited purchases follow the same account row lock.
        var lots = topUps.findByMemberIdAndPaidAtIsNotNullAndRemainingTokensGreaterThanOrderByExpiresAtAscPaymentIdAsc(
                memberId, BigDecimal.ZERO);
        var balance = new LockedBalance(account, lots, LocalDateTime.now(KOREA));
        balance.expire();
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
        void expire() {
            for (var lot : lots) {
                BigDecimal expired = lot.expireAvailable(now);
                if (expired.signum() > 0) account.expire(expired);
            }
        }

        BigDecimal freeAvailable() {
            var paidAvailable = lots.stream().map(PaymentTopUp::available).reduce(BigDecimal.ZERO, BigDecimal::add);
            return account.remainingTokens().subtract(paidAvailable).max(BigDecimal.ZERO);
        }
    }
}
