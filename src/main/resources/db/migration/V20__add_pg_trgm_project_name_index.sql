-- Enable PostgreSQL trigram extension for fast case-insensitive partial name search
-- on projects (e.g., lower(name) LIKE '%plat%').

CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX idx_projects_name_trgm
    ON projects USING GIN (lower(name) gin_trgm_ops);
