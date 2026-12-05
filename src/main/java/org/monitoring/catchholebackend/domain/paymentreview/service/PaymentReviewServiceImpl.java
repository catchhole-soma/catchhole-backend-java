package org.monitoring.catchholebackend.domain.paymentreview.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenUsageRepository;
import org.monitoring.catchholebackend.domain.aitoken.service.AiTokenService;
import org.monitoring.catchholebackend.domain.aitoken.type.AiTokenChargePolicy;
import org.monitoring.catchholebackend.domain.aitoken.type.AiTokenPurpose;
import org.monitoring.catchholebackend.domain.aitoken.type.AiTokenUsageStatus;
import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.member.type.MemberStatus;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewHistoryResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewPageResponse;
import org.monitoring.catchholebackend.domain.paymentreview.mapper.PaymentReviewMapper;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.monitoring.catchholebackend.global.exception.AppException;
import org.monitoring.catchholebackend.global.exception.CommonErrorCode;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentReviewServiceImpl implements PaymentReviewService {
    private static final int HISTORY_PAGE_SIZE = 20;
    // Initial boundary is above all persisted usage times and within the supported SQL range.
    private static final DebitCursor FIRST_PAGE =
            new DebitCursor(LocalDateTime.of(9999, 12, 31, 23, 59, 59), new UUID(0, 0));

    private final PaymentReviewProperties properties;
    private final PaymentReviewMapper mapper;
    private final AiTokenService aiTokenService;
    private final AiTokenUsageRepository usageRepository;
    private final String conditions;
    private final String terms;
    private final String privacy;

    public PaymentReviewServiceImpl(
            PaymentReviewProperties properties, PaymentReviewMapper mapper,
            AiTokenService aiTokenService, AiTokenUsageRepository usageRepository) throws IOException {
        this.properties = properties;
        this.mapper = mapper;
        this.aiTokenService = aiTokenService;
        this.usageRepository = usageRepository;
        conditions = readDocument("paid-usage-conditions.draft.ko.md");
        terms = readDocument("terms-of-service.paid.draft.ko.md");
        privacy = readDocument("privacy-policy.paid.draft.ko.md");
    }

    @Override
    public boolean isAllowed(MemberPrincipal member) {
        return member != null && member.status() == MemberStatus.ACTIVE && properties.isEnabled()
                && properties.getMemberIds().contains(member.memberId());
    }

    @Override
    public PaymentReviewPageResponse getPage(MemberPrincipal member) {
        if (!isAllowed(member)) throw new AppException(CommonErrorCode.AUTH_FORBIDDEN);
        return mapper.toPageResponse(properties, conditions, terms, privacy);
    }

    @Override
    @Transactional
    public PaymentReviewHistoryResponse getHistory(MemberPrincipal member, String cursor) {
        if (!isAllowed(member)) throw new AppException(CommonErrorCode.AUTH_FORBIDDEN);
        DebitCursor before = parseCursor(cursor);
        Long memberId = member.memberId();
        // Use the same account lock and first-use grant as the existing balance lookup.
        var balance = aiTokenService.getUsage(memberId).remainingTokens();
        var rows = usageRepository.findSettledDebitsBefore(
                memberId, AiTokenUsageStatus.SETTLED, AiTokenChargePolicy.servicePaid().version(),
                before.usedAt(), before.id(), PageRequest.of(0, HISTORY_PAGE_SIZE + 1));
        var debits = rows.stream().limit(HISTORY_PAGE_SIZE)
                .map(row -> new PaymentReviewHistoryResponse.Debit(
                        row.getId(), row.getUsedAt().toString(), description(row.getPurpose()),
                        row.getChargedTokens().stripTrailingZeros().toPlainString()))
                .toList();
        String nextCursor = null;
        if (rows.size() > HISTORY_PAGE_SIZE) {
            var last = rows.get(HISTORY_PAGE_SIZE - 1);
            nextCursor = last.getUsedAt() + "," + last.getId();
        }
        return new PaymentReviewHistoryResponse(balance.stripTrailingZeros().toPlainString(), debits, nextCursor);
    }

    private static DebitCursor parseCursor(String cursor) {
        if (cursor == null) return FIRST_PAGE;
        if (cursor.length() > 80) throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        var parts = cursor.split(",", -1);
        if (parts.length != 2) throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        try {
            var usedAt = LocalDateTime.parse(parts[0]);
            if (usedAt.getYear() < 1 || usedAt.getYear() > 9999) {
                throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
            }
            return new DebitCursor(usedAt, UUID.fromString(parts[1]));
        } catch (DateTimeParseException | IllegalArgumentException e) {
            throw new AppException(CommonErrorCode.REQUEST_INVALID_ARGUMENT);
        }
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

    private record DebitCursor(LocalDateTime usedAt, UUID id) {}

    private String readDocument(String name) throws IOException {
        return new ClassPathResource("payment-review/" + name).getContentAsString(StandardCharsets.UTF_8);
    }
}
