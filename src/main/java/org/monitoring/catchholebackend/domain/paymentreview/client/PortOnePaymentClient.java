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
import java.util.UUID;
import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import java.time.ZoneId;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaymentTopUp;
import org.springframework.beans.factory.annotation.Autowired;
import org.monitoring.catchholebackend.domain.paymentreview.exception.PaymentTopUpError;
import org.monitoring.catchholebackend.global.config.paymentreview.PaymentReviewProperties;
import org.monitoring.catchholebackend.global.exception.AppException;
import org.springframework.stereotype.Component;

@Component
public class PortOnePaymentClient {
    private final PaymentReviewProperties properties;
    private final URI baseUri;

    @Autowired
    public PortOnePaymentClient(PaymentReviewProperties properties) {
        this(properties, URI.create("https://api.portone.io/payments/"));
    }

    PortOnePaymentClient(PaymentReviewProperties properties, URI baseUri) {
        this.properties = properties;
        this.baseUri = baseUri;
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    public Optional<PaidReceipt> lookup(String paymentId) {
        var request = request(paymentId, "").GET().build();
        var response = send(request);
        if (response.statusCode() == 404) return Optional.empty();
        try {
            return parsePaid(body(response));
        } catch (DateTimeParseException e) {
            throw unavailable();
        }
    }

    public Cancellation cancel(String paymentId, UUID requestId, int amount, int expectedRemaining) {
        if (amount <= 0 || amount > expectedRemaining) throw unavailable();
        var payload = mapper.createObjectNode()
                .put("amount", amount)
                .put("currentCancellableAmount", expectedRemaining)
                .put("reason", refundReason(requestId));
        var request = request(paymentId, "/cancel")
                .header("Idempotency-Key", "\"" + requestId + "\"")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build();
        var response = send(request);
        if (response.statusCode() == 400 || response.statusCode() == 409) {
            var type = json(response).path("type").asText("");
            if ((response.statusCode() == 409 && "MAX_CANCEL_COUNT_REACHED".equals(type))
                    || (response.statusCode() == 400 && List.of("INVALID_REQUEST",
                            "NEGATIVE_PROMOTION_ADJUSTED_CANCEL_AMOUNT",
                            "PROMOTION_DISCOUNT_RETAIN_OPTION_SHOULD_NOT_BE_CHANGED").contains(type))) {
                throw new CancellationRejected();
            }
        }
        var cancellation = cancellation(body(response).path("cancellation"));
        if (cancellation.amount() != amount) throw unavailable();
        return cancellation;
    }

    public static String refundReason(UUID requestId) {
        return "캐치홀 충전 환불 " + requestId;
    }

    public static final class CancellationRejected extends RuntimeException {}

    private HttpRequest.Builder request(String paymentId, String suffix) {
        if (!paymentId.matches("review-[0-9a-f]{32}") || properties.getPortOneApiSecret() == null
                || properties.getPortOneApiSecret().isBlank()) throw unavailable();
        return HttpRequest.newBuilder(baseUri.resolve(paymentId + suffix))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "PortOne " + properties.getPortOneApiSecret())
                .header("Accept", "application/json");
    }

    private HttpResponse<byte[]> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException e) {
            throw unavailable();
        }
    }

    private JsonNode body(HttpResponse<byte[]> response) {
        if (response.statusCode() != 200) throw unavailable();
        return json(response);
    }

    private JsonNode json(HttpResponse<byte[]> response) {
        try {
            var json = mapper.readTree(response.body());
            if (json == null) throw unavailable();
            return json;
        } catch (IOException e) {
            throw unavailable();
        }
    }

    private static AppException unavailable() {
        return new AppException(PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE);
    }

    static Optional<PaidReceipt> parsePaid(JsonNode receipt) {
        if (receipt == null || !receipt.path("status").isTextual()) {
            throw new AppException(PaymentTopUpError.PAYMENT_LOOKUP_UNAVAILABLE);
        }
        var status = receipt.path("status").textValue();
        if (!List.of("PAID", "CANCELLED", "PARTIAL_CANCELLED").contains(status)) return Optional.empty();
        if (receipt.hasNonNull("cancellations") && !receipt.path("cancellations").isArray()) throw unavailable();
        var cancellations = new ArrayList<Cancellation>();
        var ids = new HashSet<String>();
        for (var entry : receipt.path("cancellations")) {
            var cancellation = cancellation(entry);
            if (!ids.add(cancellation.id())) throw unavailable();
            cancellations.add(cancellation);
        }
        var cancelled = number(receipt.path("amount").path("cancelled"));
        if (cancelled < 0 || cancelled != cancellations.stream()
                .filter(c -> "SUCCEEDED".equals(c.status())).mapToLong(Cancellation::amount).sum()
                || ("PAID".equals(status) != (cancelled == 0))
                || ("CANCELLED".equals(status) != (cancelled == number(receipt.path("amount").path("total"))))) {
            throw unavailable();
        }
        var channel = receipt.path("channel");
        var method = receipt.path("method");
        var amount = receipt.path("amount");
        var installment = method.path("installment");
        return Optional.of(new PaidReceipt(receipt.path("id").textValue(), receipt.path("storeId").textValue(),
                channel.path("key").textValue(), channel.path("type").textValue(), channel.path("pgProvider").textValue(),
                receipt.path("version").textValue(), receipt.path("currency").textValue(), method.path("type").textValue(),
                installment.isMissingNode() || installment.isNull() ? 0 : number(installment.path("month")),
                number(amount.path("total")), number(amount.path("paid")), number(amount.path("cancelled")),
                receipt.hasNonNull("paidAt") ? OffsetDateTime.parse(receipt.path("paidAt").asText()) : null,
                List.copyOf(cancellations)));
    }

    private static Cancellation cancellation(JsonNode row) {
        var id = row.path("id").asText("");
        var status = row.path("status").asText("");
        var amount = number(row.path("totalAmount"));
        if (!row.path("id").isTextual() || id.isBlank() || amount <= 0 || amount > Integer.MAX_VALUE || !List.of("REQUESTED", "SUCCEEDED", "FAILED").contains(status)) {
            throw unavailable();
        }
        return new Cancellation(id, status, amount, row.path("reason").textValue());
    }

    public record Cancellation(String id, String status, long amount, String reason) {
        public Cancellation(String id, String status, long amount) {
            this(id, status, amount, null);
        }
    }

    public void verify(PaymentTopUp expected, PaidReceipt receipt) {
        if (!expected.getPaymentId().equals(receipt.paymentId())
                || !expected.getStoreId().equals(receipt.storeId())
                || !expected.getChannelKey().equals(receipt.channelKey())
                || !"LIVE".equals(receipt.channelType()) || !"INICIS_V2".equals(receipt.provider())
                || !"V2".equals(receipt.version()) || !"KRW".equals(receipt.currency())
                || !"PaymentMethodCard".equals(receipt.method())
                || receipt.installments() < 0 || receipt.installments() > 1
                || receipt.total() != expected.getAmount()
                || receipt.cancelled() < 0 || receipt.cancelled() > receipt.total()
                || (receipt.paid() != receipt.total() && receipt.paid() != receipt.total() - receipt.cancelled())
                || (receipt.paidAt() == null && receipt.cancelled() == 0)
                || (receipt.paidAt() != null && (receipt.paidAt().isAfter(OffsetDateTime.now().plusMinutes(1))
                    || receipt.paidAt().isBefore(expected.getCreatedAt().atZone(ZoneId.systemDefault())
                            .toOffsetDateTime().minusMinutes(1))))) {
            throw new AppException(PaymentTopUpError.PAYMENT_RECEIPT_MISMATCH);
        }
    }

    private static long number(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong() ? node.longValue() : -1;
    }

    public record PaidReceipt(String paymentId, String storeId, String channelKey, String channelType,
                              String provider, String version, String currency, String method, long installments,
                              long total, long paid, long cancelled, OffsetDateTime paidAt, List<Cancellation> cancellations) {
        public PaidReceipt(String paymentId, String storeId, String channelKey, String channelType,
                           String provider, String version, String currency, String method, long installments,
                           long total, long paid, long cancelled, OffsetDateTime paidAt) {
            this(paymentId, storeId, channelKey, channelType, provider, version, currency, method,
                    installments, total, paid, cancelled, paidAt, List.of());
        }
    }
}
