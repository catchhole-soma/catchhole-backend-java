package org.monitoring.catchholebackend.domain.paymentreview.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import org.hibernate.annotations.Immutable;

@Entity
@Table(name = "paid_terms")
@Immutable
@Getter
public class PaidTerms {
    @Id
    private String version;
    private LocalDateTime effectiveAt;
    private String purchaseConditions;
    private String terms;
    private String privacy;
}
