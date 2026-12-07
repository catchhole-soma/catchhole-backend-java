package org.monitoring.catchholebackend.domain.aitoken.service;

import java.math.BigDecimal;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenAccount;
import org.monitoring.catchholebackend.domain.aitoken.entity.AiTokenUsage;

public interface AiTokenBalanceService {
    AiTokenAccount lockAccountForMember(Long memberId);

    void reserveUsage(AiTokenUsage usage);

    void settleUsage(AiTokenUsage usage, BigDecimal reserved);

    void releaseUsage(AiTokenUsage usage);
}
