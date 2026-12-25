package org.monitoring.catchholebackend.domain.paymentreview.controller;

import io.portone.sdk.server.errors.WebhookVerificationException;
import io.portone.sdk.server.webhook.Webhook;
import io.portone.sdk.server.webhook.WebhookTransaction;
import io.portone.sdk.server.webhook.WebhookTransactionCancelled;
import io.portone.sdk.server.webhook.WebhookTransactionPaid;
import io.portone.sdk.server.webhook.WebhookVerifier;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.monitoring.catchholebackend.domain.paymentreview.repository.PaymentTopUpRepository;
import org.monitoring.catchholebackend.domain.paymentreview.service.PaymentTopUpServiceImpl;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.monitoring.catchholebackend.global.exception.AppException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class PortOneWebhookController {
    private final PaymentReviewProperties properties;
    private final PaymentTopUpRepository orders;
    private final PaymentTopUpServiceImpl service;

    @PostMapping("/api/v1/payment-reviews/webhook")
    public ResponseEntity<Void> receive(@RequestBody byte[] body, @RequestHeader HttpHeaders headers) {
        var secret = properties.getWebhookSecret();
        if (secret == null || secret.isBlank()) return unavailable();
        WebhookVerifier verifier;
        try {
            verifier = new WebhookVerifier(secret);
        } catch (IllegalArgumentException e) {
            return unavailable();
        }
        Webhook event;
        try {
            var payload = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
            event = verifier.verify(payload, headers.getFirst(WebhookVerifier.HEADER_ID),
                    headers.getFirst(WebhookVerifier.HEADER_SIGNATURE), headers.getFirst(WebhookVerifier.HEADER_TIMESTAMP));
        } catch (WebhookVerificationException | CharacterCodingException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
        if (!(event instanceof WebhookTransaction transaction)) return ResponseEntity.ok().build();
        if (!(transaction instanceof WebhookTransactionPaid || transaction instanceof WebhookTransactionCancelled)) {
            return ResponseEntity.ok().build();
        }
        var data = transaction.getData();
        if (!data.getPaymentId().matches("review-[0-9a-f]{32}")) return ResponseEntity.ok().build();
        var order = orders.findById(data.getPaymentId()).orElse(null);
        if (order == null) return ResponseEntity.ok().build();
        if (!order.getStoreId().equals(data.getStoreId())) return ResponseEntity.badRequest().build();
        try {
            // Every delivery reads the current provider state, including retries and reordered events.
            if (!service.sync(order)) return unavailable();
        } catch (AppException e) {
            return unavailable();
        }
        return ResponseEntity.ok().build();
    }

    private ResponseEntity<Void> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
    }
}
