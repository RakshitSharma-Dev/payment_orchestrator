ALTER TABLE payments DROP CONSTRAINT payments_status_check;

ALTER TABLE payments ADD CONSTRAINT payments_status_check
    CHECK (status IN ('CREATED', 'PENDING', 'AUTHORIZED', 'CAPTURED', 'REFUND_PENDING', 'FAILED', 'REFUNDED'));

CREATE INDEX ix_payments_status_updated ON payments (status, updated_at);
