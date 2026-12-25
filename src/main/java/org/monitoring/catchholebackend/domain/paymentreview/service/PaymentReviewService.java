package org.monitoring.catchholebackend.domain.paymentreview.service;

import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewAccessResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaidTermsResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewHistoryResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentReviewPageResponse;

public interface PaymentReviewService {
    PaymentReviewAccessResponse getAccess(MemberPrincipal member);

    PaidTermsResponse getPublishedTerms();

    boolean isAllowed(MemberPrincipal member);

    PaymentReviewPageResponse getPage(MemberPrincipal member);

    PaymentReviewHistoryResponse getHistory(MemberPrincipal member, String cursor);
}
