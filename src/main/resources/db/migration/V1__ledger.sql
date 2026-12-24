-- Money is stored as whole minor units (paise for INR) in BIGINT. Never floating point.

CREATE TABLE accounts (
    id             UUID PRIMARY KEY,
    owner          TEXT        NOT NULL,
    currency       CHAR(3)     NOT NULL,
    -- System accounts (the outside world, e.g. a bank settlement account) may go negative;
    -- customer accounts may not. The database enforces this even if the code is wrong.
    allow_negative BOOLEAN     NOT NULL DEFAULT FALSE,
    balance_minor  BIGINT      NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT balance_not_negative CHECK (allow_negative OR balance_minor >= 0)
);

CREATE TABLE transfers (
    id              UUID PRIMARY KEY,
    idempotency_key TEXT        NOT NULL,
    request_hash    TEXT        NOT NULL,
    from_account_id UUID        NOT NULL REFERENCES accounts (id),
    to_account_id   UUID        NOT NULL REFERENCES accounts (id),
    amount_minor    BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency        CHAR(3)     NOT NULL,
    status          TEXT        NOT NULL CHECK (status IN ('PENDING', 'COMPLETED', 'REJECTED')),
    failure_reason  TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT different_accounts CHECK (from_account_id <> to_account_id),
    CONSTRAINT idempotency_key_unique UNIQUE (idempotency_key)
);

-- Double entry: every completed transfer writes one negative and one positive entry that sum to zero.
CREATE TABLE ledger_entries (
    id            BIGSERIAL PRIMARY KEY,
    transfer_id   UUID        NOT NULL REFERENCES transfers (id),
    account_id    UUID        NOT NULL REFERENCES accounts (id),
    amount_minor  BIGINT      NOT NULL CHECK (amount_minor <> 0),
    balance_after BIGINT      NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ledger_entries_account_id_id ON ledger_entries (account_id, id);
CREATE INDEX ledger_entries_transfer_id ON ledger_entries (transfer_id);

-- Transactional outbox: events are written in the same transaction as the transfer and
-- published afterwards, so an event is never lost and never sent for a rolled-back transfer.
CREATE TABLE outbox_events (
    id           BIGSERIAL PRIMARY KEY,
    aggregate_id UUID        NOT NULL,
    event_type   TEXT        NOT NULL,
    payload      JSONB       NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ
);
CREATE INDEX outbox_events_unpublished ON outbox_events (id) WHERE published_at IS NULL;
