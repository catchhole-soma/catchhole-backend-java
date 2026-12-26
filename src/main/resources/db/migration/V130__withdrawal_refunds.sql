ALTER TABLE payment_top_ups ADD COLUMN withdrawal_at TIMESTAMP;
CREATE INDEX idx_payment_top_ups_withdrawal_member
    ON payment_top_ups (member_id, payment_id) WHERE member_id IS NOT NULL;
