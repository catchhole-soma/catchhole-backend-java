package org.monitoring.catchholebackend.global.config.paymentreview;

import io.portone.sdk.server.webhook.WebhookVerifier;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "payment-review")
public class PaymentReviewProperties {
    private boolean enabled;
    private boolean publicEnabled;
    private LocalDateTime shutdownAt;
    private String webhookSecret = "";
    private Set<Long> memberIds = new HashSet<>();
    private String storeId = "";
    private String channelKey = "";
    private boolean checkoutEnabled;
    private String checkoutChannelKey = "";
    private String portOneApiSecret = "";

    public boolean isVerifiedCheckoutReady() {
        if (!checkoutEnabled || !isLookupReady() || webhookSecret == null || webhookSecret.isBlank()) return false;
        try {
            new WebhookVerifier(webhookSecret);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public boolean isLookupReady() {
        return !portOneApiSecret.isBlank()
                && storeId.trim().startsWith("store-") && checkoutChannelKey.trim().startsWith("channel-key-")
                && !channelKey.trim().equals(checkoutChannelKey.trim());
    }
}
