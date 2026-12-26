-- Composite descending indexes with UUIDv7 tie-breakers to power keyset/cursor
-- pagination for comments and notifications without offset scans or in-memory sorts.

CREATE INDEX idx_task_comments_task_created_desc
    ON task_comments (task_id, created_at DESC, id DESC);

CREATE INDEX idx_notifications_recipient_inbox_id
    ON notifications (recipient_id, created_at DESC, id DESC)
    WHERE archived_at IS NULL;
