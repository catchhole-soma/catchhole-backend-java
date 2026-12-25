package org.monitoring.catchholebackend.domain.paymentreview.dto.response;

public record PaidTermsResponse(String consentVersion, String purchaseConditions, String terms, String privacy) {}
