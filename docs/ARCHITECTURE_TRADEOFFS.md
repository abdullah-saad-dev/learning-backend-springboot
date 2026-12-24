# Architecture Tradeoffs, Drawbacks & Roadmap

This document catalogs the known architectural drawbacks, scaling bottlenecks, and reliability gaps in **Managable**, along with the concrete production upgrades planned for future iterations.

---

## Executive Summary

| Area | Current Implementation | Drawback at Scale | Target Production Upgrade | Priority |
|---|---|---|---|---|
| **Multi-instance SSE** | In-memory `ConcurrentHashMap` in `NotificationSseBroker` | Pushes only reach clients connected to the same JVM replica | Redis Pub/Sub (or Kafka/RabbitMQ) fan-out across replicas | High |
| **Event Durability** | `@Async @TransactionalEventListener(AFTER_COMMIT)` | Push/email lost if JVM crashes after commit or SMTP is down | Transactional Outbox (`outbox_events` + `FOR UPDATE SKIP LOCKED` relay) | High |
| **Nginx SSE Buffering** | Generic `location /api/` proxy in `frontend/nginx.conf` | Nginx default buffering & 60s read timeout drop/delay SSE streams | Dedicated `location /api/notifications/stream` block | High |
| **SSE Reconnect Replay** | Best-effort push; client reconciles via `GET` on reload | Short disconnects miss real-time events until manual refresh/reload | Replay missed events via `Last-Event-ID` header | Medium |
| **SSE Connection Caps** | Unlimited emitters per user | A single user/script opening thousands of tabs exhausts FDs/memory | Cap concurrent emitters per user & per IP | Medium |
| **Pagination Strategy** | Offset pagination (`page`/`size`, clamped via properties) | High-write feeds drift/duplicate across pages; deep `OFFSET` scans degrade | Cursor / keyset pagination `(created_at, id)` | Medium |
| **Activity Log Indexing** | Native query filtering `changes ->> 'projectId'` JSONB | Unindexed JSONB extraction causes sequential scans as `audit_logs` grows | Dedicated indexed `project_id` column (or GIN/expression index) | Medium |
| **Mention Member Loading** | Loads full `project.membersWithRole` JPA entity map | Fetches unnecessary columns/associations on large projects | Lightweight projection (`id, username, email`) | Low |
| **Client Boot Member Fan-Out** | `App.jsx` calls `GET /api/projects/{id}/members` per project on login | HTTP-level N+1 requests when a user belongs to many projects | Lazy-load members on project open or add a bulk endpoint | Low |
| **Project Search & Boot Hydration** | Unpaginated `ProjectRepository.search`; frontend eager `listTasks()` | Large workspaces transfer all tasks/projects on initial login | Paginated `GET /api/projects` + lazy view-scoped task loading | Medium |
| **Avatar Storage** | Base64 data URLs in `users.avatar_url` | Bloats DB rows, backups, and comment/member JSON payloads | Object storage (S3/MinIO) + short CDN URLs | Medium |
| **Table Growth & Retention** | Archived `notifications` and `audit_logs` never purged | Indefinite table/index growth slows writes and backups | Retention policy / monthly partitioning / cold archive | Low |
| **JWT Revocation Window** | Stateless 15-min access JWT | Logged-out/demoted users retain access until token expires | Short-TTL denylist in Redis for critical revocations | Low |
| **Async Executor Bounds** | Default Spring `@Async` task executor | Slow SMTP bursts can queue unbounded tasks or starve threads | Custom bounded `ThreadPoolTaskExecutor` + rejection policy | Medium |
| **Rate Limiting** | Per-node Nginx `limit_req_zone` | Limits multiply across horizontally scaled proxy instances | Distributed Redis-backed rate limiting (e.g. Bucket4j/Gateway) | Low |
| **Observability** | Structured logs only | No dashboards/alerts for active SSE count, delivery lag, or SMTP errors | Micrometer + Prometheus metrics & Grafana alerts | Medium |

---

## Detailed Findings & Upgrade Paths

### 1. Horizontal Scaling & Real-Time SSE

- **Single-JVM Emitter Registry** (`NotificationSseBroker.java`)
  - *Problem:* `emittersByUser` lives in local JVM heap. Behind a load balancer with 2+ app replicas, a comment `POST` hitting Replica A will not push to a user whose SSE connection lives on Replica B.
  - *Upgrade:* Publish serialized `NotificationPushEvent` / `TaskCommentPushEvent` messages to **Redis Pub/Sub** (or a message broker). Every replica subscribes and fans out to its local `SseEmitter` list.
- **Dedicated Nginx SSE Proxy Block** (`frontend/nginx.conf`)
  - *Problem:* `/api/notifications/stream` currently shares `location /api/` with standard REST traffic. While the backend sends `X-Accel-Buffering: no`, Nginx's default `proxy_read_timeout` (60s) and `Connection` header handling can prematurely close idle streams.
  - *Upgrade:* Add an explicit block before `location /api/`:
    ```nginx
    location = /api/notifications/stream {
        proxy_pass http://app:8080;
        proxy_http_version 1.1;
        proxy_set_header Connection '';
        proxy_buffering off;
        proxy_cache off;
        proxy_read_timeout 3600s;
        proxy_send_timeout 3600s;
    }
    ```
- **No `Last-Event-ID` Replay**
  - *Problem:* Notifications emit an SSE `id:`, but `NotificationController.stream` does not read the `Last-Event-ID` header. A brief network drop forces a full inbox refetch or wait until reload.
  - *Upgrade:* Accept `@RequestHeader(name = "Last-Event-ID", required = false)` on `/api/notifications/stream` and replay newer rows from PostgreSQL on reconnect.
- **Unbounded SSE Connections per User**
  - *Problem:* Nothing stops a misbehaving client from opening hundreds of concurrent streams per account, tying up servlet async contexts and file descriptors.
  - *Upgrade:* Enforce a configurable `app.sse.max-connections-per-user` cap (evicting the oldest emitter or returning `429 Too Many Requests`).

---

### 2. Event Durability & Async Reliability

- **Transactional Outbox Pattern** (`NotificationEventListener.java`, `NotificationSseBroker.java`)
  - *Problem:* Both email delivery (`@Async @TransactionalEventListener(AFTER_COMMIT)`) and SSE broadcasts execute **after** commit in volatile memory. If the JVM crashes between DB commit and listener execution, or if SMTP returns a transient 5xx, the event is permanently lost (and there are no retries or dead-letter queue).
  - *Upgrade:* Insert an `outbox_events(id, aggregate_type, event_type, payload, status, attempts, next_attempt_at, created_at)` row **inside the same database transaction**. A background relay worker claims rows with `SELECT ... FOR UPDATE SKIP LOCKED`, dispatches emails/broker pushes, retries with exponential backoff, and marks permanently failing rows `FAILED` for inspection/replay.
- **Bounded `@Async` Executor**
  - *Problem:* Without an explicit `TaskExecutor` bean, Spring's `@Async` falls back to `SimpleAsyncTaskExecutor` or default pool behavior that offers weak backpressure during SMTP slowdowns.
  - *Upgrade:* Define a dedicated bounded `ThreadPoolTaskExecutor` (e.g. core/max pool, finite queue, graceful shutdown, MDC propagation) for outbound email.

---

### 3. Pagination, Query Performance & Indexing

- **Offset → Cursor (Keyset) Pagination**
  - *What was done:* `GET /api/notifications` and `GET /api/tasks/{taskId}/comments` now use bounded offset pagination (`page`, `size` clamped by `app.pagination.*` properties) and `AuditLogRepository.findProjectActivity` enforces `LIMIT :limit`.
  - *Remaining drawback:* Under heavy concurrent inserts, offset pages shift (causing duplicates or skipped items between `page=0` and `page=1`), and deep offsets force PostgreSQL to scan and discard prior rows.
  - *Upgrade:* Switch high-churn feeds (comments, notifications, activity) to **keyset pagination** using `(created_at, id) < (:cursorCreatedAt, :cursorId)`.
- **Unindexed JSONB Filter in Project Activity** (`AuditLogRepository.java`)
  - *Problem:* `a.changes ->> 'projectId' = CAST(:projectId AS text)` executes a JSONB key extraction that cannot use standard B-tree indexes.
  - *Upgrade:* Promote `project_id UUID` to a first-class nullable column on `audit_logs` with a composite index `(project_id, created_at DESC)`.
- **Heavy Member Fetch on Comment Creation** (`TaskCommentService.java`)
  - *Problem:* Loading `task.getProject().getMembersWithRole()` hydrates full `User` entities (including `avatarUrl` blobs and roles) just to match `@mentions` and collect recipient UUIDs.
  - *Upgrade:* Fetch a lightweight projection query `(id, username, email)` for project members.
- **Client-Side HTTP Fan-Out for Project Members** (`frontend/src/App.jsx`)
  - *Problem:* `loadMembersForProjects` issues one `GET /api/projects/{id}/members` request per project on initial workspace load.
  - *Upgrade:* Load member lists lazily when a project, task drawer, or New Task modal opens, or expose a batched `GET /api/projects/members` endpoint.
- **Unpaginated Project List & Eager Frontend Task Loading** (`ProjectRepository.java`, `frontend/src/App.jsx`)
  - *Problem:* `ProjectRepository.search` returns all matching projects in memory with exact-match `upper(name)` only; the frontend `listTasks()` eagerly fetches every page of tasks on boot.
  - *Upgrade:* Paginate `GET /api/projects` with trigram/ILIKE search (`pg_trgm`) and load tasks per active view/filter on demand.

---

### 4. Storage & Data Retention

- **Base64 Avatars in PostgreSQL** (`users.avatar_url`)
  - *Problem:* Storing data-URI images inside `users` inflates every comment, member list, and notification join payload.
  - *Upgrade:* Upload resized avatars to S3/MinIO/R2 and store only the CDN URL in `users.avatar_url`.
- **Retention & Partitioning** (`notifications`, `audit_logs`)
  - *Problem:* `SweepingService` cleans expired refresh tokens and OTPs, but archived `notifications` and old `audit_logs` accumulate indefinitely.
  - *Upgrade:* Extend scheduled maintenance (under the same PostgreSQL advisory lock) to purge archived notifications older than e.g. 90 days, and consider monthly range partitioning on `audit_logs`.

---

### 5. Security & Observability

- **Stateless JWT Revocation Window**
  - *Problem:* Access tokens stay valid for `app.jwt.ttl-minutes` (15m) even after logout or role demotion.
  - *Upgrade:* Accept the short TTL for normal flows, or add a Redis `jti`/user-revocation timestamp check for high-security deployments.
- **Distributed Rate Limiting**
  - *Problem:* `limit_req_zone` in `frontend/nginx.conf` is local to a single Nginx instance.
  - *Upgrade:* Move auth/API rate limits to Redis-backed sliding windows if running multiple edge proxies.
- **Metrics & Alerting**
  - *Problem:* No runtime telemetry for SSE emitter count, dropped connections, outbox depth, or email send failure rates.
  - *Upgrade:* Add Micrometer gauges/counters exposed via `/actuator/prometheus` (e.g., `sse.emitters.active`, `notifications.created`, `notifications.email.failures`, `comments.created`).

---

## Configuration Knobs Already Externalized

The following bounds are controlled via `src/main/resources/application.properties` (and overridable via Spring Boot environment variables):

```properties
app.pagination.notifications.default-size=20
app.pagination.notifications.max-size=50
app.pagination.comments.default-size=20
app.pagination.comments.max-size=50
app.pagination.activity.max-size=50
app.comments.notification-snippet-max-length=160
app.sse.emitter-timeout-ms=1800000
app.sse.heartbeat-interval-ms=25000
```
