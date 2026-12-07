package org.monitoring.catchholebackend.domain.paymentreview.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(requiredProperties = "credited")
public record PaymentTopUpConfirmResponse(boolean credited) {}
