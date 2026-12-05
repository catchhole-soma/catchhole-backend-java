package org.monitoring.catchholebackend.domain.paymentreview.mapper;

import java.math.BigDecimal;
import java.util.List;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenUsageRepository.SettledDebit;
import org.monitoring.catchholebackend.domain.aitoken.type.AiTokenPurpose;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewAccessResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewHistoryResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewPageResponse;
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
                storeId.startsWith("store-") && channelKey.startsWith("channel-key-"),
                conditions, terms, privacy);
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
