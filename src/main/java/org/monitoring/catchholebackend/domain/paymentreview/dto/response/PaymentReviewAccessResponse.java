package org.monitoring.catchholebackend.domain.paymentreview.dto.response;

public record PaymentReviewAccessResponse(boolean allowed, boolean historyAllowed, boolean purchaseAllowed) {}
