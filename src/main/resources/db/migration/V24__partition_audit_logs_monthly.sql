-- Convert audit_logs to native PostgreSQL monthly declarative range partitioning
-- on created_at with a DEFAULT safety partition so old months can be dropped
-- instantaneously (DROP TABLE) instead of generating heavy DELETE/VACUUM bloat.

-- Rename existing table, primary key constraint, and indexes before creating
-- the partitioned parent so names do not collide.
ALTER TABLE audit_logs RENAME TO audit_logs_legacy;
ALTER TABLE audit_logs_legacy RENAME CONSTRAINT audit_logs_pkey TO audit_logs_legacy_pkey;
ALTER INDEX IF EXISTS idx_audit_logs_entity_created_at RENAME TO idx_audit_logs_legacy_entity_created_at;
ALTER INDEX IF EXISTS idx_audit_logs_project_created_id RENAME TO idx_audit_logs_legacy_project_created_id;
ALTER INDEX IF EXISTS idx_audit_logs_created_at RENAME TO idx_audit_logs_legacy_created_at;

CREATE TABLE audit_logs
(
    id          UUID        NOT NULL DEFAULT UUIDV7(),
    action      TEXT        NOT NULL,
    entity_type TEXT        NOT NULL,
    entity_id   UUID        NOT NULL,
    project_id  UUID,
    actor_id    UUID        NOT NULL,
    changes     JSONB       NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    -- PostgreSQL requires the partition key to be part of every PRIMARY KEY / UNIQUE constraint.
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

-- Indexes declared on the partitioned parent automatically propagate to existing
-- and future child partitions.
CREATE INDEX idx_audit_logs_entity_created_at
    ON audit_logs (entity_type, entity_id, created_at DESC);

CREATE INDEX idx_audit_logs_project_created_id
    ON audit_logs (project_id, created_at DESC, id DESC)
    WHERE project_id IS NOT NULL;

CREATE INDEX idx_audit_logs_created_at
    ON audit_logs (created_at);

-- Pre-create monthly partitions covering -7 months through +3 months around current UTC month
-- using naive TIMESTAMP arithmetic converted with AT TIME ZONE 'UTC' so DST transitions never
-- skew partition boundaries.
DO $$
DECLARE
    base_month   TIMESTAMP := date_trunc('month', now() AT TIME ZONE 'UTC');
    month_offset INT;
    part_start   TIMESTAMP;
    part_end     TIMESTAMP;
    part_name    TEXT;
BEGIN
    FOR month_offset IN -7..3 LOOP
        part_start := base_month + make_interval(months => month_offset);
        part_end   := base_month + make_interval(months => month_offset + 1);
        part_name  := format('audit_logs_%s', to_char(part_start, 'YYYY_MM'));

        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS %I PARTITION OF audit_logs FOR VALUES FROM (%L) TO (%L)',
            part_name,
            part_start AT TIME ZONE 'UTC',
            part_end AT TIME ZONE 'UTC'
        );
    END LOOP;
END $$;

-- Safety net so writes outside the pre-created range (e.g., clock skew or delayed backfill)
-- never fail with "no partition of relation found for row".
CREATE TABLE IF NOT EXISTS audit_logs_default PARTITION OF audit_logs DEFAULT;

-- Move any existing rows into the new partitioned table and drop the legacy copy.
INSERT INTO audit_logs (id, action, entity_type, entity_id, project_id, actor_id, changes, created_at)
SELECT id, action, entity_type, entity_id, project_id, actor_id, changes, created_at
  FROM audit_logs_legacy;

DROP TABLE audit_logs_legacy;
