-- Transactional outbox table for durable asynchronous email delivery.
-- Intentionally has no foreign keys to users/projects/tasks so queued events
-- survive entity deletions and remain decoupled from domain table cascades.

CREATE TABLE outbox_events (
    id              UUID         PRIMARY KEY DEFAULT uuidv7(),
    aggregate_type  VARCHAR(64)  NOT NULL,
    aggregate_id    UUID         NOT NULL,
    event_type      VARCHAR(64)  NOT NULL,
    payload         JSONB        NOT NULL,
    status          VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    attempts        INT          NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_error      TEXT,
    request_id      VARCHAR(64),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    processed_at    TIMESTAMPTZ,
    CONSTRAINT chk_outbox_events_status CHECK (status IN ('PENDING', 'PROCESSING', 'SENT', 'FAILED'))
);

CREATE INDEX idx_outbox_events_due
    ON outbox_events (next_attempt_at ASC, id ASC)
    WHERE status = 'PENDING';

CREATE INDEX idx_outbox_events_processing
    ON outbox_events (next_attempt_at ASC)
    WHERE status = 'PROCESSING';

CREATE INDEX idx_outbox_events_cleanup
    ON outbox_events (status, processed_at)
    WHERE status IN ('SENT', 'FAILED');
