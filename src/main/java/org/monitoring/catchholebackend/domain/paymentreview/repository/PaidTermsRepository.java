package org.monitoring.catchholebackend.domain.paymentreview.repository;

import java.time.LocalDateTime;
import java.util.Optional;
import org.monitoring.catchholebackend.domain.paymentreview.entity.PaidTerms;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaidTermsRepository extends JpaRepository<PaidTerms, String> {
    Optional<PaidTerms> findFirstByEffectiveAtLessThanEqualOrderByEffectiveAtDesc(LocalDateTime now);
}
