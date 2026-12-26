-- Promote project_id to an indexed column on audit_logs so project activity queries
-- avoid unindexed JSONB key extraction (changes ->> 'projectId') and task subqueries.

ALTER TABLE audit_logs ADD COLUMN project_id UUID;

UPDATE audit_logs
   SET project_id = entity_id
 WHERE entity_type = 'PROJECT'
   AND project_id IS NULL;

UPDATE audit_logs
   SET project_id = (changes ->> 'projectId')::uuid
 WHERE entity_type = 'TASK'
   AND project_id IS NULL
   AND (changes ->> 'projectId') ~ '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$';

UPDATE audit_logs a
   SET project_id = t.project_id
  FROM tasks t
 WHERE a.entity_type = 'TASK'
   AND a.project_id IS NULL
   AND a.entity_id = t.id;

CREATE INDEX idx_audit_logs_project_created_id
    ON audit_logs (project_id, created_at DESC, id DESC)
    WHERE project_id IS NOT NULL;
