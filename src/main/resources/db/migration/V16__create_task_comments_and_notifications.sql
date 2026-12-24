-- Task comments with @mention support and persistent in-app notifications (SSE inbox).

CREATE TABLE task_comments (
    id         UUID        PRIMARY KEY DEFAULT uuidv7(),
    task_id    UUID        NOT NULL REFERENCES tasks (id) ON DELETE CASCADE,
    author_id  UUID        REFERENCES users (id) ON DELETE SET NULL,
    body       TEXT        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ,
    CONSTRAINT chk_task_comments_body CHECK (LENGTH(TRIM(body)) BETWEEN 1 AND 4000)
);

CREATE INDEX idx_task_comments_task_created
    ON task_comments (task_id, created_at ASC);

CREATE TABLE notifications (
    id           UUID         PRIMARY KEY DEFAULT uuidv7(),
    recipient_id UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    actor_id     UUID         REFERENCES users (id) ON DELETE SET NULL,
    project_id   UUID         REFERENCES projects (id) ON DELETE CASCADE,
    task_id      UUID         REFERENCES tasks (id) ON DELETE CASCADE,
    comment_id   UUID         REFERENCES task_comments (id) ON DELETE CASCADE,
    type         VARCHAR(32)  NOT NULL,
    title        VARCHAR(200) NOT NULL,
    body         TEXT,
    read_at      TIMESTAMPTZ,
    archived_at  TIMESTAMPTZ,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_notifications_type CHECK (
        type IN ('TASK_ASSIGNED', 'TASK_MENTIONED', 'TASK_COMMENTED', 'PROJECT_MANAGER_PROMOTED')
    )
);

CREATE INDEX idx_notifications_recipient_inbox
    ON notifications (recipient_id, created_at DESC)
    WHERE archived_at IS NULL;

CREATE INDEX idx_notifications_recipient_unread
    ON notifications (recipient_id)
    WHERE read_at IS NULL AND archived_at IS NULL;
