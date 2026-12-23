-- Workflow states, priorities, and human-readable per-project task keys (e.g. TASK-1).
--
-- key_prefix is intentionally NOT globally unique: enforcing global uniqueness across
-- tenants would act as an existence oracle letting one tenant probe another tenant's
-- project prefix. Uniqueness is instead enforced per project on (project_id, task_number).

ALTER TABLE projects
    ADD COLUMN key_prefix VARCHAR(10) NOT NULL DEFAULT 'PRJ',
    ADD COLUMN next_task_number INTEGER NOT NULL DEFAULT 1,
    ADD CONSTRAINT chk_projects_key_prefix CHECK (key_prefix ~ '^[A-Z][A-Z0-9]{1,9}$'),
    ADD CONSTRAINT chk_projects_next_task_number CHECK (next_task_number >= 1);

-- Backfill key_prefix for existing projects by stripping non-alphanumeric characters,
-- uppercasing, and taking the first 4 characters when they form a valid prefix.
UPDATE projects
SET key_prefix = CASE
    WHEN UPPER(REGEXP_REPLACE(name, '[^A-Za-z0-9]', '', 'g')) ~ '^[A-Z][A-Z0-9]'
        THEN LEFT(UPPER(REGEXP_REPLACE(name, '[^A-Za-z0-9]', '', 'g')), 4)
    ELSE 'PRJ'
END;

ALTER TABLE tasks
    ADD COLUMN status VARCHAR(24) NOT NULL DEFAULT 'TODO',
    ADD COLUMN priority VARCHAR(16) NOT NULL DEFAULT 'NONE',
    ADD COLUMN task_number INTEGER NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_tasks_status CHECK (status IN ('BACKLOG', 'TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE', 'CANCELLED')),
    ADD CONSTRAINT chk_tasks_priority CHECK (priority IN ('NONE', 'LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    ADD CONSTRAINT chk_tasks_task_number CHECK (task_number >= 0);

-- Sync workflow status from the legacy boolean flag.
UPDATE tasks
SET status = CASE
    WHEN done THEN 'DONE'
    ELSE 'TODO'
END;

-- Assign sequential task numbers per project ordered by creation time.
WITH numbered AS (
    SELECT id,
           ROW_NUMBER() OVER (PARTITION BY project_id ORDER BY created_at ASC, id ASC) AS seq
    FROM tasks
)
UPDATE tasks t
SET task_number = numbered.seq
FROM numbered
WHERE t.id = numbered.id;

-- Advance each project's counter past the highest assigned task number.
UPDATE projects p
SET next_task_number = COALESCE(sub.max_seq, 0) + 1
FROM (
    SELECT project_id, MAX(task_number) AS max_seq
    FROM tasks
    GROUP BY project_id
) sub
WHERE p.id = sub.project_id;

-- Partial unique index: enforces uniqueness for every service-created task (task_number > 0)
-- while allowing raw SQL inserts in tests that omit task_number (defaulting to 0).
CREATE UNIQUE INDEX uq_tasks_project_task_number
    ON tasks (project_id, task_number)
    WHERE task_number > 0;

CREATE INDEX idx_tasks_project_status_priority
    ON tasks (project_id, status, priority);
