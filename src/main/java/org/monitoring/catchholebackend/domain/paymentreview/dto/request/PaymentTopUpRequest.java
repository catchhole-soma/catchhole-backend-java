package org.monitoring.catchholebackend.domain.paymentreview.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record PaymentTopUpRequest(@NotBlank @Size(max = 20) String productId) {}
