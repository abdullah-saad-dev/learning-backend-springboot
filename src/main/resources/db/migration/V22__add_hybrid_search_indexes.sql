-- Hybrid search support: stored weighted tsvector columns + GIN indexes for full-text search
-- and pg_trgm GIN indexes for substring & typo tolerance across tasks and task comments.

CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- Tasks: weighted tsvector (title = A, details = B) maintained automatically by PostgreSQL.
-- Intentionally unmapped on the JPA Task entity so ddl-auto=validate passes and Hibernate
-- never attempts to write the generated column.
ALTER TABLE tasks
    ADD COLUMN search_vector tsvector
    GENERATED ALWAYS AS (
        setweight(to_tsvector('english', coalesce(title, '')), 'A') ||
        setweight(to_tsvector('english', coalesce(details, '')), 'B')
    ) STORED;

CREATE INDEX idx_tasks_search_vector
    ON tasks USING GIN (search_vector);

CREATE INDEX idx_tasks_title_trgm
    ON tasks USING GIN (lower(title) gin_trgm_ops);

CREATE INDEX idx_tasks_details_trgm
    ON tasks USING GIN (lower(details) gin_trgm_ops)
    WHERE details IS NOT NULL;

-- Supports fast exact/prefix task key lookup when joining projects.key_prefix.
CREATE INDEX idx_projects_key_prefix_lower
    ON projects (lower(key_prefix));

-- Task comments: stored tsvector + trigram GIN index on lower(body).
ALTER TABLE task_comments
    ADD COLUMN search_vector tsvector
    GENERATED ALWAYS AS (
        to_tsvector('english', coalesce(body, ''))
    ) STORED;

CREATE INDEX idx_task_comments_search_vector
    ON task_comments USING GIN (search_vector);

CREATE INDEX idx_task_comments_body_trgm
    ON task_comments USING GIN (lower(body) gin_trgm_ops);
