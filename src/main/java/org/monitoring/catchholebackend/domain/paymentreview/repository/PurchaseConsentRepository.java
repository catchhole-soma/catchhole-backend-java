package org.monitoring.catchholebackend.domain.paymentreview.repository;

import java.util.UUID;
import java.util.Optional;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PurchaseConsent;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PurchaseConsentRepository extends JpaRepository<PurchaseConsent, String> {
    Optional<PurchaseConsent> findByMemberIdAndRequestId(Long memberId, UUID requestId);
}
