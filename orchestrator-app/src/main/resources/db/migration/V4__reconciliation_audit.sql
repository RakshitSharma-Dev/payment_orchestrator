CREATE TABLE reconciliation_audit_runs (
    id                uuid        PRIMARY KEY,
    started_at        timestamptz NOT NULL,
    completed_at      timestamptz,
    status            text        NOT NULL
                                  CHECK (status IN ('RUNNING', 'PASSED', 'DISCREPANCIES', 'PARTIAL', 'FAILED')),
    psp_count         integer     NOT NULL DEFAULT 0,
    payment_count     integer     NOT NULL DEFAULT 0,
    settlement_count  integer     NOT NULL DEFAULT 0,
    discrepancy_count integer     NOT NULL DEFAULT 0,
    detail            text
);

CREATE INDEX ix_reconciliation_audit_runs_started
    ON reconciliation_audit_runs (started_at DESC);

CREATE TABLE reconciliation_discrepancies (
    id                     uuid        PRIMARY KEY,
    run_id                 uuid        NOT NULL REFERENCES reconciliation_audit_runs (id) ON DELETE CASCADE,
    psp                    text,
    payment_id             uuid,
    type                   text        NOT NULL,
    local_amount_minor     bigint,
    settlement_amount_minor bigint,
    detail                 text        NOT NULL,
    created_at             timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ix_reconciliation_discrepancies_run
    ON reconciliation_discrepancies (run_id, type);
