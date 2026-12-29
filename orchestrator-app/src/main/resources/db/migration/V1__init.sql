CREATE TABLE payments (
    id uuid PRIMARY KEY,
    merchant_id text NOT NULL,
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    currency char(3) NOT NULL,
    method_token text NOT NULL,
    status text NOT NULL CHECK (status IN ('CREATED', 'AUTHORIZED', 'CAPTURED', 'FAILED', 'REFUNDED')),
    psp text,
    psp_ref text,
    idempotency_key text NOT NULL,
    request_hash text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ux_payments_merchant_idempotency UNIQUE (merchant_id, idempotency_key)
);

CREATE TABLE payment_attempts (
    id uuid PRIMARY KEY,
    payment_id uuid NOT NULL REFERENCES payments (id),
    psp text NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('SUCCESS', 'FAILED', 'ERROR')),
    error_class text,
    latency_ms integer NOT NULL CHECK (latency_ms >= 0),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ix_payment_attempts_psp_created ON payment_attempts (psp, created_at DESC);
CREATE INDEX ix_payment_attempts_payment ON payment_attempts (payment_id);

CREATE TABLE ledger_entries (
    id uuid PRIMARY KEY,
    payment_id uuid NOT NULL REFERENCES payments (id),
    account text NOT NULL,
    direction text NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    entry_kind text NOT NULL CHECK (entry_kind IN ('CAPTURE', 'REFUND')),
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ux_ledger_once UNIQUE (payment_id, entry_kind, account, direction)
);

CREATE INDEX ix_ledger_payment ON ledger_entries (payment_id);

CREATE OR REPLACE FUNCTION reject_ledger_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger_entries is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_ledger_no_update
    BEFORE UPDATE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();

CREATE TRIGGER trg_ledger_no_delete
    BEFORE DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();
