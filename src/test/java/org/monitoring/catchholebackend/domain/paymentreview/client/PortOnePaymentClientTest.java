package org.monitoring.catchholebackend.domain.paymentreview.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.monitoring.catchholebackend.global.exception.AppException;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import com.sun.net.httpserver.HttpServer;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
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
    void cancellationUsesQuotedRequestIdAndChecksRemainingBalance() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var paymentId = "review-0123456789abcdef0123456789abcdef";
        var key = UUID.randomUUID();
        var error = new AtomicReference<String>();
        var sentKey = new AtomicReference<String>();
        var sentBody = new AtomicReference<com.fasterxml.jackson.databind.JsonNode>();
        server.createContext("/payments/" + paymentId + "/cancel", exchange -> {
            sentKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            sentBody.set(mapper.readTree(exchange.getRequestBody()));
            if (error.get() != null) {
                var body = mapper.createObjectNode().put("type", error.get()).toString()
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(409, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
                return;
            }
            var response = """
                    {"cancellation":{"id":"cancel-1","status":"REQUESTED","totalAmount":700}}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            var properties = mock(PaymentReviewProperties.class);
            when(properties.getPortOneApiSecret()).thenReturn("test");
            var client = new PortOnePaymentClient(properties,
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/payments/"));
            assertThat(client.cancel(paymentId, key, 700, 2900))
                    .isEqualTo(new PortOnePaymentClient.Cancellation("cancel-1", "REQUESTED", 700));
            assertThat(sentKey.get()).isEqualTo("\"" + key + "\"");
            assertThat(sentBody.get().path("currentCancellableAmount").intValue()).isEqualTo(2900);
            assertThat(sentBody.get().path("amount").intValue()).isEqualTo(700);
            assertThat(sentBody.get().path("reason").textValue()).isEqualTo(PortOnePaymentClient.refundReason(key));
            error.set("MAX_CANCEL_COUNT_REACHED");
            assertThatThrownBy(() -> client.cancel(paymentId, key, 700, 2900))
                    .isInstanceOf(PortOnePaymentClient.CancellationRejected.class);
            error.set("IDEMPOTENCY_OUTSTANDING_REQUEST");
            assertThatThrownBy(() -> client.cancel(paymentId, key, 700, 2900)).isInstanceOf(AppException.class);
            error.set("CANCELLABLE_AMOUNT_CONSISTENCY_BROKEN");
            assertThatThrownBy(() -> client.cancel(paymentId, key, 700, 2900)).isInstanceOf(AppException.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void readsCompletedCancellationsAndIgnoresPendingAmounts() throws Exception {
        var receipt = PortOnePaymentClient.parsePaid(mapper.readTree("""
                {"status":"PARTIAL_CANCELLED","amount":{"total":2900,"paid":2900,"cancelled":700},
                 "cancellations":[
                 {"id":"first","status":"SUCCEEDED","totalAmount":700},
                 {"id":"next","status":"REQUESTED","totalAmount":100}]}
                """)).orElseThrow();
        assertThat(receipt.cancelled()).isEqualTo(700);
        assertThat(receipt.paidAt()).isNull();
        assertThat(receipt.cancellations()).hasSize(2);
    }
}
