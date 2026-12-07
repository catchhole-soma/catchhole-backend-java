package org.monitoring.catchholebackend.domain.paymentreview.mapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenUsageRepository.SettledDebit;
import org.monitoring.catchholebackend.domain.aitoken.type.AiTokenPurpose;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewAccessResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewHistoryResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewPageResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpHistoryResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpOrderResponse;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.springframework.stereotype.Component;

@Component
public class PaymentReviewMapper {
    public PaymentReviewAccessResponse toAccessResponse(boolean allowed) {
        return new PaymentReviewAccessResponse(allowed);
    }

    public PaymentReviewPageResponse toPageResponse(PaymentReviewProperties properties,
            String conditions, String terms, String privacy) {
        String storeId = properties.getStoreId().trim();
        String channelKey = properties.getChannelKey().trim();
        return new PaymentReviewPageResponse(storeId, channelKey,
                !properties.isCheckoutEnabled() && storeId.startsWith("store-") && channelKey.startsWith("channel-key-"),
                conditions, terms, privacy, properties.isVerifiedCheckoutReady());
    }

    public PaymentTopUpOrderResponse toOrderResponse(PaymentTopUp order) {
        String orderName = "캐치홀 " + order.getProductName() + " (" + order.getCreditedTokens() / 10_000 + "만 캐치홀 토큰)";
        return new PaymentTopUpOrderResponse(order.getPaymentId(), order.getStoreId(), order.getChannelKey(),
                orderName, order.getAmount());
    }

    public PaymentTopUpHistoryResponse toTopUpHistoryResponse(List<PaymentTopUp> orders, String nextCursor, LocalDateTime now) {
        var topUps = orders.stream().map(order -> new PaymentTopUpHistoryResponse.TopUp(
                order.getPaymentId(), order.getPaidAt().toString(), order.getExpiresAt().toString(),
                order.getProductName(), order.getAmount(), Long.toString(order.getCreditedTokens()),
                order.expiredAsOf(now).stripTrailingZeros().toPlainString())).toList();
        return new PaymentTopUpHistoryResponse(topUps, nextCursor);
    }

    public PaymentReviewHistoryResponse toHistoryResponse(
            BigDecimal remainingTokens, List<SettledDebit> rows, String nextCursor) {
        var debits = rows.stream()
                .map(row -> new PaymentReviewHistoryResponse.Debit(
                        row.getId(), row.getUsedAt().toString(), description(row.getPurpose()),
                        row.getChargedTokens().stripTrailingZeros().toPlainString()))
                .toList();
        return new PaymentReviewHistoryResponse(remainingTokens.stripTrailingZeros().toPlainString(), debits, nextCursor);
    }

    private static String description(AiTokenPurpose purpose) {
        return switch (purpose) {
            case VALIDATION_PLANNER, VALIDATION_RELATED_SELECTION, VALIDATION_COVERAGE,
                    VALIDATION_JUDGE, VALIDATION_TYPO, VALIDATION_QUERY_EMBEDDING,
                    VALIDATION_INDEX_EMBEDDING -> "원고 오류 검사";
            case CHAT_INTERPRETATION, CHAT_ANSWER, CHAT_QUERY_EMBEDDING -> "AI 대화";
            case RELATIONSHIP_EXTRACTION, RELATIONSHIP_COMPARISON -> "관계 분석";
            case SETTING_EXTRACTION, SUBJECT_RESOLUTION, CHUNK_EMBEDDING -> "설정 추출";
            case WORLD_SETTING_EXTRACTION, WORLD_SETTING_SUBJECT_RESOLUTION -> "세계관 설정 추출";
            case WORLD_SETTING_COMPARISON -> "세계관 설정 비교";
            case CHARACTER_FACT_COMPARISON -> "캐릭터 설정 비교";
            case OPERATIONAL_BACKFILL -> "설정 갱신";
        };
    }
}
