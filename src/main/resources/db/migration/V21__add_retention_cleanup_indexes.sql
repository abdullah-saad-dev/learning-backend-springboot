-- Targeted indexes for nightly retention deletes in SweepingService so purging
-- old archived notifications and aged audit logs avoids full table scans.

CREATE INDEX idx_notifications_archived_at
    ON notifications (archived_at)
    WHERE archived_at IS NOT NULL;

CREATE INDEX idx_audit_logs_created_at
    ON audit_logs (created_at);
