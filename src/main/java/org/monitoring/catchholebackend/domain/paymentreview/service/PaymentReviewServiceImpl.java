package org.monitoring.catchholebackend.domain.paymentreview.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.UUID;
import org.monitoring.catchholebackend.domain.aitoken.repository.AiTokenUsageRepository;
import org.monitoring.catchholebackend.domain.aitoken.service.AiTokenService;
import org.monitoring.catchholebackend.domain.aitoken.type.AiTokenChargePolicy;
import org.monitoring.catchholebackend.domain.aitoken.type.AiTokenUsageStatus;
import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.member.type.MemberStatus;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaidTermsResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewAccessResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewHistoryResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewPageResponse;
import org.monitoring.catchholebackend.domain.paymentreview.mapper.PaymentReviewMapper;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaidTermsRepository;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentTopUpRepository;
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
    private final PaidTermsRepository publications;
    private final PaymentTopUpRepository orders;
    private final String conditions;
    private final String terms;
    private final String privacy;

    public PaymentReviewServiceImpl(
            PaymentReviewProperties properties, PaymentReviewMapper mapper,
            AiTokenService aiTokenService, AiTokenUsageRepository usageRepository,
            PaidTermsRepository publications, PaymentTopUpRepository orders) throws IOException {
        this.publications = publications;
        this.orders = orders;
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
        return getAccess(member).allowed();
    }

    @Override
    public PaymentReviewAccessResponse getAccess(MemberPrincipal member) {
        if (member == null || member.status() != MemberStatus.ACTIVE) {
            return new PaymentReviewAccessResponse(false, false, false);
        }
        boolean reviewer = isReviewer(member);
        boolean purchase = canPurchase(reviewer) && currentTerms().isPresent();
        boolean history = reviewer || purchase || orders.existsByMemberId(member.memberId());
        return new PaymentReviewAccessResponse(history, history, purchase);
    }

    private boolean isReviewer(MemberPrincipal member) {
        return properties.isEnabled() && properties.getMemberIds().contains(member.memberId());
    }

    private boolean canPurchase(boolean reviewer) {
        var shutdown = properties.getShutdownAt();
        return (reviewer || properties.isPublicEnabled()) && properties.isVerifiedCheckoutReady()
                && (shutdown == null || now().isBefore(shutdown));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of("Asia/Seoul"));
    }

    private Optional<PaidTermsResponse> currentTerms() {
        return publications.findFirstByEffectiveAtLessThanEqualOrderByEffectiveAtDesc(now())
                .map(row -> new PaidTermsResponse(row.getVersion(), row.getPurchaseConditions(),
                        row.getTerms(), row.getPrivacy()));
    }

    @Override
    public PaidTermsResponse getPublishedTerms() {
        return currentTerms().orElseThrow(() -> new AppException(CommonErrorCode.RESOURCE_NOT_FOUND));
    }

    @Override
    public PaymentReviewPageResponse getPage(MemberPrincipal member) {
        if (!isAllowed(member)) throw new AppException(CommonErrorCode.AUTH_FORBIDDEN);
        boolean reviewer = isReviewer(member);
        var published = currentTerms();
        boolean live = canPurchase(reviewer) && published.isPresent();
        String store = properties.getStoreId().trim();
        String testKey = properties.getChannelKey().trim();
        boolean test = reviewer && !properties.isCheckoutEnabled()
                && store.startsWith("store-") && testKey.startsWith("channel-key-");
        var documents = published.orElseGet(() -> reviewer
                ? new PaidTermsResponse("", conditions, terms, privacy)
                : new PaidTermsResponse("", "", "", ""));
        return mapper.toPageResponse(documents, live || test ? store : "",
                live ? properties.getCheckoutChannelKey().trim() : test ? testKey : "", test, live);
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
        var page = rows.subList(0, Math.min(rows.size(), HISTORY_PAGE_SIZE));
        String nextCursor = null;
        if (rows.size() > HISTORY_PAGE_SIZE) {
            var last = page.getLast();
            nextCursor = last.getUsedAt() + "," + last.getId();
        }
        return mapper.toHistoryResponse(balance, page, nextCursor);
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

    private record DebitCursor(LocalDateTime usedAt, UUID id) {}

    private String readDocument(String name) throws IOException {
        return new ClassPathResource("payment-review/" + name).getContentAsString(StandardCharsets.UTF_8);
    }
}
