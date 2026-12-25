CREATE TABLE paid_terms (
    version VARCHAR(64) PRIMARY KEY CHECK (length(trim(version)) > 0),
    effective_at TIMESTAMP NOT NULL UNIQUE,
    purchase_conditions TEXT NOT NULL CHECK (length(trim(purchase_conditions)) > 0),
    terms TEXT NOT NULL CHECK (length(trim(terms)) > 0),
    privacy TEXT NOT NULL CHECK (length(trim(privacy)) > 0)
);

CREATE TABLE payment_purchase_consents (
    payment_id VARCHAR(39) PRIMARY KEY REFERENCES payment_top_ups(payment_id),
    member_id BIGINT NOT NULL,
    request_id UUID NOT NULL,
    product_id VARCHAR(20) NOT NULL,
    amount INTEGER NOT NULL CHECK (amount > 0),
    consent_version VARCHAR(64) NOT NULL REFERENCES paid_terms(version),
    accepted_at TIMESTAMP NOT NULL,
    UNIQUE (member_id, request_id)
);

CREATE INDEX idx_payment_top_ups_paid_recheck
    ON payment_top_ups (next_check_at, payment_id)
    WHERE paid_at IS NOT NULL AND cancelled_amount < amount;
