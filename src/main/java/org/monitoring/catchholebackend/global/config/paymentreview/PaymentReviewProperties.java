package org.monitoring.catchholebackend.global.config.paymentreview;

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
    private Set<Long> memberIds = new HashSet<>();
    private String storeId = "";
    private String channelKey = "";
    private boolean checkoutEnabled;
    private String checkoutChannelKey = "";
    private String portOneApiSecret = "";

    public boolean isVerifiedCheckoutReady() {
        return checkoutEnabled && !portOneApiSecret.isBlank()
                && storeId.trim().startsWith("store-") && checkoutChannelKey.trim().startsWith("channel-key-")
                && !channelKey.trim().equals(checkoutChannelKey.trim());
    }
}
