ALTER TABLE ai_token_accounts ADD COLUMN frozen_tokens NUMERIC(22,2) NOT NULL DEFAULT 0 CHECK (frozen_tokens >= 0);
ALTER TABLE payment_top_ups
    ADD COLUMN frozen_tokens NUMERIC(22,2) NOT NULL DEFAULT 0,
    ADD COLUMN recovered_tokens NUMERIC(22,2) NOT NULL DEFAULT 0,
    ADD COLUMN cancelled_amount INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN next_shutdown_check_at TIMESTAMP,
    ADD COLUMN refund_review BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_refund_balance CHECK (
        frozen_tokens BETWEEN 0 AND remaining_tokens - reserved_tokens
        AND recovered_tokens BETWEEN 0 AND credited_tokens - remaining_tokens - expired_tokens
        AND cancelled_amount BETWEEN 0 AND amount
    );

CREATE TABLE payment_refunds (
    request_id UUID PRIMARY KEY,
    payment_id VARCHAR(39) NOT NULL REFERENCES payment_top_ups(payment_id),
    amount INTEGER NOT NULL CHECK (amount > 0),
    provider_id TEXT,
    expected_remaining INTEGER NOT NULL,
    tokens NUMERIC(22,2) NOT NULL CHECK (tokens >= 0),
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    next_check_at TIMESTAMP NOT NULL
);
CREATE INDEX idx_payment_refunds_order ON payment_refunds(payment_id, created_at DESC);
CREATE UNIQUE INDEX idx_payment_refunds_pending ON payment_refunds(payment_id) WHERE status = 'PROCESSING';
CREATE INDEX idx_payment_refunds_recovery ON payment_refunds(next_check_at) WHERE status = 'PROCESSING';
