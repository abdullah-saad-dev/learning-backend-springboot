-- Tracks already-delivered outbox event UUIDs so redelivered Kafka messages
-- (at-least-once semantics after a crash or rebalance) are safely skipped instead
-- of sending duplicate emails. Purged nightly by SweepingService.
CREATE TABLE processed_outbox_events (
    event_id     UUID        PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_processed_outbox_events_processed_at
    ON processed_outbox_events (processed_at);
