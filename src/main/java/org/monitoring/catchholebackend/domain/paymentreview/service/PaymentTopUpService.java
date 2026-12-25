package org.monitoring.catchholebackend.domain.paymentreview.service;

import org.monitoring.catchholebackend.domain.auth.security.MemberPrincipal;
import org.monitoring.catchholebackend.domain.paymentreview.dto.request.PaymentTopUpRequest;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpConfirmResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpHistoryResponse;
import org.monitoring.catchholebackend.domain.paymentreview.dto.response.PaymentTopUpOrderResponse;

public interface PaymentTopUpService {
    PaymentTopUpOrderResponse createTopUpOrder(MemberPrincipal viewer, PaymentTopUpRequest request);

    PaymentTopUpConfirmResponse confirmTopUp(MemberPrincipal viewer, String paymentId);

    PaymentTopUpHistoryResponse getTopUpHistory(MemberPrincipal viewer, String cursor);
}
