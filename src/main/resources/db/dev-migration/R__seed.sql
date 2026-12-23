-- DEVELOPMENT SEED. Repeatable, so Flyway re-runs it whenever this file's checksum
-- changes, and it must therefore be safe to run twice.
--
-- This file lives in db/dev-migration, which only application-dev.properties adds to
-- spring.flyway.locations. It creates logins with a committed password hash, so it must
-- never be on the classpath scan of a production profile.
--
-- The account below leads the seeded projects. Its id is a literal rather than
-- generated, so re-running this file adopts the same rows instead of orphaning them.
-- Dev password for both seeded accounts: Password123!
INSERT INTO users (id, username, email, password_hash, role, enabled)
VALUES ('01f114c2-5520-77a8-9226-cbfd1ea7e4b2', 'Abdullah Saad',
        'abdullahsaad@gmail.com',
        '$2a$12$UNT6EkiIjZ6B8RmztSHzqusF705R/O8b.S01q7T5eiqu35RAiDkGq',
        'ADMIN', TRUE),
       ('01f114c2-5520-77a8-9226-cbfd1ea7e4b3', 'Alice Smith',
        'alice@example.com',
        '$2a$12$UNT6EkiIjZ6B8RmztSHzqusF705R/O8b.S01q7T5eiqu35RAiDkGq',
        'USER', TRUE)
ON CONFLICT (id) DO NOTHING;

-- Migrate already-seeded dev users off previous unknown hashes.
UPDATE users
SET password_hash = '$2a$12$UNT6EkiIjZ6B8RmztSHzqusF705R/O8b.S01q7T5eiqu35RAiDkGq'
WHERE id IN (
    '01f114c2-5520-77a8-9226-cbfd1ea7e4b2',
    '01f114c2-5520-77a8-9226-cbfd1ea7e4b3'
)
  AND password_hash IN (
    '$2a$12$SZy.77vRu0c7TRwTyely8uIpkFb5IBgYDDREENL74YjK7U4VbWO.q',
    '$2a$12$m73wtVgdDN6KNF7m57W7DOYpSzeBQAa9b0K/.H0esHwB2YWydP71a'
);

-- Tasks belong to a project, not a user, so a project has to exist before any task
-- can be seeded. Literal ids for the same reason the user has one: ON CONFLICT then
-- makes a second run a no-op instead of appending another pair of projects. status,
-- priority and version are left to their column defaults.
INSERT INTO projects (id, name, description, status, priority, start_date, due_date, key_prefix)
VALUES ('01f114c3-1a40-7b21-9c55-2f6d0e83a411', 'Task API',
        'The service these seeded tasks were written against',
        'IN_PROGRESS', 'HIGH',
        CURRENT_DATE - 7, CURRENT_DATE + 30, 'TASK'),
       ('01f114c3-1a40-7b21-9c55-2f6d0e83a412', 'Personal',
        'Somewhere to put tasks that belong to no larger effort',
        'PLANNED', 'LOW',
        CURRENT_DATE, CURRENT_DATE + 90, 'PERS'),
       ('01f114c3-1a40-7b21-9c55-2f6d0e83a413', 'Secret Internal Audit',
        'Confidential audit project that Abdullah Saad is not permitted to see',
        'IN_PROGRESS', 'HIGH',
        CURRENT_DATE - 5, CURRENT_DATE + 30, 'AUD')
ON CONFLICT (id) DO NOTHING;

-- Ensure previously seeded projects get clean key_prefix values if still on the V15 default.
UPDATE projects p
SET key_prefix = v.key_prefix
FROM (VALUES
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'TASK'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a412'::uuid, 'PERS'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a413'::uuid, 'AUD')
) AS v(id, key_prefix)
WHERE p.id = v.id
  AND p.key_prefix IN ('PRJ', 'SECR');

-- Project membership and roles (MANAGER, MEMBER) are stored in the projects_users join table.
INSERT INTO projects_users (project_id, user_id, role)
VALUES ('01f114c3-1a40-7b21-9c55-2f6d0e83a411', '01f114c2-5520-77a8-9226-cbfd1ea7e4b2', 'MANAGER'),
       ('01f114c3-1a40-7b21-9c55-2f6d0e83a412', '01f114c2-5520-77a8-9226-cbfd1ea7e4b2', 'MEMBER'),
       ('01f114c3-1a40-7b21-9c55-2f6d0e83a413', '01f114c2-5520-77a8-9226-cbfd1ea7e4b3', 'MANAGER')
ON CONFLICT (project_id, user_id) DO UPDATE SET role = EXCLUDED.role;

-- id is left to the column default so re-seeding never collides with existing rows,
-- and version to its DEFAULT 0 so seeded rows start where a freshly persisted one
-- would. The NOT EXISTS guard is what makes a second run a no-op: without it every
-- checksum change would append another four copies. It matches on any project this
-- user leads rather than on 'Task API' alone, because a database seeded before V7
-- had these same four tasks moved into the 'Personal' project that migration built,
-- and they must not be seeded a second time here.
INSERT INTO tasks (title, details, created_at, done, project_id)
SELECT v.title, v.details, v.created_at, v.done, '01f114c3-1a40-7b21-9c55-2f6d0e83a411'
FROM (VALUES
    ('Write the schema',       'DDL for the tasks table',                     NOW() - INTERVAL '3 days', TRUE),
    ('Wire up JPA repository', 'Swap InMemoryTaskRepository for the JPA one',  NOW() - INTERVAL '2 days', TRUE),
    ('Add integration tests',  'Cover create, list, update, delete',           NOW() - INTERVAL '1 day',  FALSE),
    ('Document the API',       NULL,                                          NOW(),                     FALSE)
) AS v(title, details, created_at, done)
WHERE NOT EXISTS (
    SELECT 1
    FROM tasks t
    JOIN projects p ON p.id = t.project_id
    JOIN projects_users pu ON p.id = pu.project_id
    WHERE t.title = v.title
      AND pu.user_id = '01f114c2-5520-77a8-9226-cbfd1ea7e4b2'
);

INSERT INTO tasks (title, details, created_at, done, project_id)
SELECT v.title, v.details, v.created_at, v.done, '01f114c3-1a40-7b21-9c55-2f6d0e83a413'
FROM (VALUES
    ('Conduct penetration test',    'Test perimeter security and API defenses', NOW() - INTERVAL '2 days', FALSE),
    ('Review SOC2 compliance',      'Verify access controls and data isolation', NOW() - INTERVAL '1 day',  TRUE),
    ('Rotate cloud provider keys',  'Regenerate root credentials',               NOW(),                     FALSE)
) AS v(title, details, created_at, done)
WHERE NOT EXISTS (
    SELECT 1
    FROM tasks t
    WHERE t.title = v.title
      AND t.project_id = '01f114c3-1a40-7b21-9c55-2f6d0e83a413'
);

-- Deadlines and assignees (V12). Both are applied as follow-up statements rather than in
-- the inserts above so that a database seeded before V12 - whose tasks already exist and
-- are skipped by the NOT EXISTS guards - gets them too. Only filled where still NULL, so
-- values changed through the API are never overwritten.
UPDATE tasks t
SET due_date = v.due_date
FROM (VALUES
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'Add integration tests',      CURRENT_DATE + 3),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'Document the API',           CURRENT_DATE + 10),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a413'::uuid, 'Conduct penetration test',   CURRENT_DATE + 5),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a413'::uuid, 'Rotate cloud provider keys', CURRENT_DATE + 1)
) AS v(project_id, title, due_date)
WHERE t.project_id = v.project_id
  AND t.title = v.title
  AND t.due_date IS NULL;

-- Each project's tasks go to a member of that project: an assignee outside the project
-- would be able to see the task through the assignment but not the project it lives in.
UPDATE tasks t
SET assignee_id = v.user_id
FROM (VALUES
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, '01f114c2-5520-77a8-9226-cbfd1ea7e4b2'::uuid),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a413'::uuid, '01f114c2-5520-77a8-9226-cbfd1ea7e4b3'::uuid)
) AS v(project_id, user_id)
WHERE t.project_id = v.project_id
  AND t.assignee_id IS NULL;

-- Workflow states, priorities, and task numbers (V15). Applied idempotently so databases
-- seeded before V15 get varied workflow states and priorities without overwriting edits.
UPDATE tasks t
SET status = v.status,
    done = (v.status = 'DONE')
FROM (VALUES
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'Write the schema',          'DONE'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'Wire up JPA repository',    'DONE'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'Add integration tests',     'IN_PROGRESS'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'Document the API',          'BACKLOG'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a413'::uuid, 'Conduct penetration test',  'IN_REVIEW'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a413'::uuid, 'Review SOC2 compliance',    'DONE'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a413'::uuid, 'Rotate cloud provider keys','TODO')
) AS v(project_id, title, status)
WHERE t.project_id = v.project_id
  AND t.title = v.title
  AND t.status IN ('TODO', 'DONE')
  AND ((t.done = FALSE AND t.status = 'TODO') OR (t.done = TRUE AND t.status = 'DONE'));

UPDATE tasks t
SET priority = v.priority
FROM (VALUES
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'Write the schema',          'HIGH'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'Wire up JPA repository',    'MEDIUM'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'Add integration tests',     'HIGH'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a411'::uuid, 'Document the API',          'LOW'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a413'::uuid, 'Conduct penetration test',  'URGENT'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a413'::uuid, 'Review SOC2 compliance',    'MEDIUM'),
    ('01f114c3-1a40-7b21-9c55-2f6d0e83a413'::uuid, 'Rotate cloud provider keys','URGENT')
) AS v(project_id, title, priority)
WHERE t.project_id = v.project_id
  AND t.title = v.title
  AND t.priority = 'NONE';

WITH missing AS (
    SELECT t.id,
           COALESCE(m.max_num, 0) + ROW_NUMBER() OVER (PARTITION BY t.project_id ORDER BY t.created_at ASC, t.id ASC) AS seq
    FROM tasks t
    LEFT JOIN (
        SELECT project_id, MAX(task_number) AS max_num
        FROM tasks
        GROUP BY project_id
    ) m ON m.project_id = t.project_id
    WHERE t.task_number = 0
)
UPDATE tasks t
SET task_number = missing.seq
FROM missing
WHERE t.id = missing.id;

UPDATE projects p
SET next_task_number = GREATEST(p.next_task_number, COALESCE(sub.max_seq, 0) + 1)
FROM (
    SELECT project_id, MAX(task_number) AS max_seq
    FROM tasks
    GROUP BY project_id
) sub
WHERE p.id = sub.project_id;
