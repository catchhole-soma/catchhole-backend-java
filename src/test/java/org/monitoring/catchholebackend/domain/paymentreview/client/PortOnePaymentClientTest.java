package org.monitoring.catchholebackend.domain.paymentreview.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

class PortOnePaymentClientTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void parsesPortOneV2CardApproval() throws Exception {
        var receipt = PortOnePaymentClient.parsePaid(mapper.readTree("""
                {
                  "status": "PAID", "id": "review-0123456789abcdef0123456789abcdef",
                  "storeId": "store-example", "version": "V2", "currency": "KRW",
                  "channel": { "key": "channel-key-example", "type": "LIVE", "pgProvider": "INICIS_V2" },
                  "method": { "type": "PaymentMethodCard", "installment": { "month": 0 } },
                  "amount": { "total": 2900, "paid": 2900, "cancelled": 0 }, "paidAt": "2026-12-07T15:00:00+09:00"
                }
                """));

        assertThat(receipt).contains(new PortOnePaymentClient.PaidReceipt(
                "review-0123456789abcdef0123456789abcdef", "store-example", "channel-key-example",
                "LIVE", "INICIS_V2", "V2", "KRW", "PaymentMethodCard", 0, 2900, 2900, 0,
                OffsetDateTime.parse("2026-12-07T15:00:00+09:00")));
    }

    @Test
    void cancelledPaymentCannotBeCredited() throws Exception {
        assertThat(PortOnePaymentClient.parsePaid(mapper.readTree("""
                { "status": "CANCELLED" }
                """))).isEmpty();
    }
}
