CREATE TABLE payment_top_ups (
    payment_id VARCHAR(39) PRIMARY KEY,
    member_id BIGINT REFERENCES members(id) ON DELETE SET NULL,
    store_id VARCHAR(100) NOT NULL,
    channel_key VARCHAR(100) NOT NULL,
    product_name VARCHAR(40) NOT NULL,
    amount INTEGER NOT NULL CHECK (amount > 0),
    credited_tokens BIGINT NOT NULL CHECK (credited_tokens > 0),
    remaining_tokens NUMERIC(22,2) NOT NULL DEFAULT 0,
    reserved_tokens NUMERIC(22,2) NOT NULL DEFAULT 0,
    expired_tokens NUMERIC(22,2) NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    paid_at TIMESTAMP,
    expires_at TIMESTAMP,
    next_check_at TIMESTAMP NOT NULL,
    CONSTRAINT ck_payment_top_ups_balance CHECK (
        remaining_tokens BETWEEN 0 AND credited_tokens
        AND reserved_tokens BETWEEN 0 AND remaining_tokens
        AND expired_tokens BETWEEN 0 AND credited_tokens - remaining_tokens
    ),
    CONSTRAINT ck_payment_top_ups_paid CHECK ((paid_at IS NULL) = (expires_at IS NULL))
);

CREATE INDEX idx_payment_top_ups_member_paid
    ON payment_top_ups (member_id, paid_at DESC, payment_id DESC) WHERE paid_at IS NOT NULL;
CREATE INDEX idx_payment_top_ups_member_available
    ON payment_top_ups (member_id, expires_at, payment_id) WHERE remaining_tokens > 0;
CREATE INDEX idx_payment_top_ups_pending
    ON payment_top_ups (next_check_at, payment_id) WHERE paid_at IS NULL;

CREATE TABLE ai_token_paid_reservations (
    request_id UUID NOT NULL REFERENCES ai_token_usages(request_id) ON DELETE CASCADE,
    payment_id VARCHAR(39) NOT NULL REFERENCES payment_top_ups(payment_id),
    reserved_tokens NUMERIC(22,2) NOT NULL CHECK (reserved_tokens > 0),
    PRIMARY KEY (request_id, payment_id)
);
