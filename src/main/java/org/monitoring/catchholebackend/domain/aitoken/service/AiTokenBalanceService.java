package org.monitoring.catchholebackend.domain.aitoken.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenAccount;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenUsage;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;

public interface AiTokenBalanceService {
    AiTokenAccount lockAccountForMember(Long memberId);

    void creditTopUp(PaymentTopUp order, LocalDateTime paidAt);

    void reserveUsage(AiTokenUsage usage);

    void settleUsage(AiTokenUsage usage, BigDecimal reserved);

    void releaseUsage(AiTokenUsage usage);
}
