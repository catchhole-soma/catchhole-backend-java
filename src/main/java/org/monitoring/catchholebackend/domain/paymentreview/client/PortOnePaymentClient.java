package org.monitoring.catchholebackend.domain.paymentreview.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.monitoring.catchholebackend.domain.paymentreview.exception.PaymentTopUpError;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.monitoring.catchholebackend.global.exception.AppException;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PortOnePaymentClient {
    private final PaymentReviewProperties properties;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    public Optional<PaidReceipt> lookupPaid(String paymentId) {
        var request = HttpRequest.newBuilder(URI.create("https://api.portone.io/payments/" + paymentId))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "PortOne " + properties.getPortOneApiSecret())
                .header("Accept", "application/json").GET().build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 404) return Optional.empty();
            if (response.statusCode() != 200) throw new AppException(PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE);
            return parsePaid(mapper.readTree(response.body()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AppException(PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE);
        } catch (IOException | DateTimeParseException e) {
            throw new AppException(PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE);
        }
    }

    static Optional<PaidReceipt> parsePaid(JsonNode receipt) {
        if (receipt == null || !receipt.path("status").isTextual()) {
            throw new AppException(PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE);
        }
        if (!"PAID".equals(receipt.path("status").textValue())) return Optional.empty();
        var channel = receipt.path("channel");
        var method = receipt.path("method");
        var amount = receipt.path("amount");
        var installment = method.path("installment");
        return Optional.of(new PaidReceipt(receipt.path("id").textValue(), receipt.path("storeId").textValue(),
                channel.path("key").textValue(), channel.path("type").textValue(), channel.path("pgProvider").textValue(),
                receipt.path("version").textValue(), receipt.path("currency").textValue(), method.path("type").textValue(),
                installment.isMissingNode() || installment.isNull() ? 0 : number(installment.path("month")),
                number(amount.path("total")), number(amount.path("paid")), number(amount.path("cancelled")),
                OffsetDateTime.parse(receipt.path("paidAt").asText())));
    }

    private static long number(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong() ? node.longValue() : -1;
    }

    public record PaidReceipt(String paymentId, String storeId, String channelKey, String channelType,
                              String provider, String version, String currency, String method, long installments,
                              long total, long paid, long cancelled, OffsetDateTime paidAt) {}
}
