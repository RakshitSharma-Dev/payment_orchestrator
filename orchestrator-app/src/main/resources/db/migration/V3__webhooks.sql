-- Webhook subscriptions: each merchant registers a URL to receive events.
-- method_token-level filtering is left for a future version; here we deliver
-- every payment state change for the subscriber's merchant.
CREATE TABLE webhook_subscriptions (
    id          uuid PRIMARY KEY,
    merchant_id text        NOT NULL,
    url         text        NOT NULL,
    secret      text        NOT NULL,  -- HMAC-SHA256 signing secret (hex)
    enabled     boolean     NOT NULL DEFAULT true,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ux_webhook_merchant_url UNIQUE (merchant_id, url)
);

-- Outbox of events to deliver.  One row per (subscription, event).
-- max_attempts = 0 means unlimited retries until success.
CREATE TABLE webhook_deliveries (
    id               uuid        PRIMARY KEY,
    subscription_id  uuid        NOT NULL REFERENCES webhook_subscriptions (id),
    payment_id       uuid        NOT NULL REFERENCES payments (id),
    event_type       text        NOT NULL,   -- e.g. payment.captured
    payload          text        NOT NULL,   -- JSON
    status           text        NOT NULL DEFAULT 'PENDING'
                                 CHECK (status IN ('PENDING', 'DELIVERED', 'FAILED')),
    attempts         integer     NOT NULL DEFAULT 0,
    max_attempts     integer     NOT NULL DEFAULT 5,
    next_attempt_at  timestamptz NOT NULL DEFAULT now(),
    last_response    text,                   -- HTTP status or error from last attempt
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ix_webhook_deliveries_pending
    ON webhook_deliveries (next_attempt_at)
    WHERE status = 'PENDING';

CREATE INDEX ix_webhook_deliveries_subscription
    ON webhook_deliveries (subscription_id);
