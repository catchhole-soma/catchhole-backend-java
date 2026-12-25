package org.monitoring.catchholebackend.domain.paymentreview.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.monitoring.catchholebackend.domain.paymentreview.controller.PortOneWebhookController;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentTopUpRepository;
import org.monitoring.catchholebackend.domain.paymentreview.service.PaymentTopUpServiceImpl;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.springframework.http.HttpHeaders;

class PortOneWebhookTest {
    private final byte[] key = "local-webhook-test-secret".getBytes(StandardCharsets.UTF_8);
    private final PaymentTopUpRepository orders = mock(PaymentTopUpRepository.class);
    private final PaymentTopUpServiceImpl service = mock(PaymentTopUpServiceImpl.class);
    private final PaymentReviewProperties properties = mock(PaymentReviewProperties.class);
    private final PortOneWebhookController controller = new PortOneWebhookController(properties, orders, service);
    private final PaymentTopUp order = PaymentTopUp.order(1L, "store", "channel", "basic", 2900, 4000000,
            LocalDateTime.now());
    private final String payload = """
            {"type":"Transaction.Paid","timestamp":"2026-12-01T00:00:00Z",
             "data":{"storeId":"store","paymentId":"%s","transactionId":"tx"}}
            """.formatted(order.getPaymentId());

    @Test
    void verifiesRawPayloadAndRejectsStaleSignaturesBeforeLookup() throws Exception {
        when(properties.getWebhookSecret()).thenReturn("whsec_" + Base64.getEncoder().encodeToString(key));
        long now = Instant.now().getEpochSecond();
        var headers = signed(now);
        var bytes = payload.getBytes(StandardCharsets.UTF_8);
        assertThat(controller.receive(payload.strip().getBytes(StandardCharsets.UTF_8), headers)
                .getStatusCode().value()).isEqualTo(400);
        assertThat(controller.receive(bytes, signed(now - 301)).getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(orders, service);
        when(orders.findById(order.getPaymentId())).thenReturn(Optional.of(order));
        when(service.sync(order)).thenReturn(true);
        assertThat(controller.receive(bytes, headers).getStatusCode().value()).isEqualTo(200);
        verify(service).sync(order);
    }

    @Test
    void signedFailureDoesNotTriggerApprovalLookup() throws Exception {
        when(properties.getWebhookSecret()).thenReturn("whsec_" + Base64.getEncoder().encodeToString(key));
        var failed = payload.replace("Transaction.Paid", "Transaction.Failed");
        var headers = signed(Instant.now().getEpochSecond(), failed);
        assertThat(controller.receive(failed.getBytes(StandardCharsets.UTF_8), headers)
                .getStatusCode().value()).isEqualTo(200);
        verifyNoInteractions(orders, service);
    }

    private HttpHeaders signed(long seconds) throws Exception {
        return signed(seconds, payload);
    }

    private HttpHeaders signed(long seconds, String payload) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        var signed = "event." + seconds + "." + payload;
        var headers = new HttpHeaders();
        headers.set("webhook-id", "event");
        headers.set("webhook-timestamp", Long.toString(seconds));
        headers.set("webhook-signature", "v1," + Base64.getEncoder().encodeToString(
                mac.doFinal(signed.getBytes(StandardCharsets.UTF_8))));
        return headers;
    }
}
