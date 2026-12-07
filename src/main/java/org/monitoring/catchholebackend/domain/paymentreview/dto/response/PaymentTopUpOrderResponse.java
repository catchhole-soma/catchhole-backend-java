package org.monitoring.catchholebackend.domain.paymentreview.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(requiredProperties = {"paymentId", "storeId", "channelKey", "orderName", "amount"})
public record PaymentTopUpOrderResponse(
        String paymentId, String storeId, String channelKey, String orderName, int amount
) {}
