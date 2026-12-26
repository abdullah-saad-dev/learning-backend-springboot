# Architecture Tradeoffs, Drawbacks & Roadmap

This document catalogs the known architectural drawbacks, scaling bottlenecks, and reliability gaps in **Managable**, along with the concrete production upgrades planned for future iterations.

Pending items appear at the top; completed improvements are listed at the bottom.

---

## Pending / Not Yet Implemented

### Executive Summary

| Area | Current Implementation | Drawback at Scale | Target Production Upgrade | Priority |
|---|---|---|---|---|
| **Multi-instance SSE** | In-memory `ConcurrentHashMap` in `NotificationSseBroker` | Pushes only reach clients connected to the same JVM replica | Redis Pub/Sub (or Kafka/RabbitMQ) fan-out across replicas | High |
| **Cross-Replica SSE Event Durability** | Live SSE pushes run in memory after commit (emails already use the PostgreSQL outbox below) | In-flight SSE pushes are lost if a JVM crashes after commit or hits another replica | Add Redis Pub/Sub relay for cross-replica SSE pushes | High |
| **Outbox Polling & Cloud-Native Delivery** | `OutboxRelayService` polls PostgreSQL every 5s (`FOR UPDATE SKIP LOCKED` + 5m lease) and sends via raw SMTP (`JavaMailSender`) | Periodic DB polling adds read/lock load & up to 5s latency across many replicas; raw SMTP lacks bounce/reputation management; crash between SMTP accept and DB `SENT` update can cause at-least-once duplicate sends | Stream `outbox_events` via PostgreSQL WAL / CDC (e.g., Debezium) into Amazon SQS (Visibility Timeout + DLQ) or Kafka/MSK, deliver via AWS SES, and use idempotency keys | Medium |
| **Pagination Strategy** | Offset pagination (`page`/`size`, clamped via properties) | High-write feeds drift/duplicate across pages; deep `OFFSET` scans degrade | Cursor / keyset pagination `(created_at, id)` | Medium |
| **Activity Log Indexing** | Native query filtering `changes ->> 'projectId'` JSONB | Unindexed JSONB extraction causes sequential scans as `audit_logs` grows | Dedicated indexed `project_id` column (or GIN/expression index) | Medium |
| **Project Search & Boot Hydration** | Unpaginated `ProjectRepository.search`; frontend eager `listTasks()` | Large workspaces transfer all tasks/projects on initial login | Paginated `GET /api/projects` + lazy view-scoped task loading | Medium |
| **Avatar Storage** | Base64 data URLs in `users.avatar_url` | Bloats DB rows, backups, and comment/member JSON payloads | Object storage (S3/MinIO) + short CDN URLs | Medium |
| **Observability** | Structured logs only | No dashboards/alerts for active SSE count, delivery lag, or SMTP errors | Micrometer + Prometheus metrics & Grafana alerts | Medium |
| **Mention Member Loading** | Loads full `project.membersWithRole` JPA entity map | Fetches unnecessary columns/associations on large projects | Lightweight projection (`id, username, email`) | Low |
| **Client Boot Member Fan-Out** | `App.jsx` calls `GET /api/projects/{id}/members` per project on login | HTTP-level N+1 requests when a user belongs to many projects | Lazy-load members on project open or add a bulk endpoint | Low |
| **Table Growth & Retention** | Archived `notifications` and `audit_logs` never purged | Indefinite table/index growth slows writes and backups | Retention policy / monthly partitioning / cold archive | Low |
| **JWT Revocation Window** | Stateless 15-min access JWT | Logged-out/demoted users retain access until token expires | Short-TTL denylist in Redis for critical revocations | Low |
| **Distributed Rate Limiting** | Per-node Nginx `limit_req_zone` | Limits multiply across horizontally scaled proxy instances | Distributed Redis-backed rate limiting (e.g. Bucket4j/Gateway) | Low |

---

### Detailed Findings & Upgrade Paths

#### 1. Horizontal Scaling & Real-Time SSE

- **Single-JVM Emitter Registry** (`NotificationSseBroker.java`)
  - *Problem:* `emittersByUser` lives in local JVM heap. Behind a load balancer with 2+ app replicas, a comment `POST` hitting Replica A will not push to a user whose SSE connection lives on Replica B.
  - *Upgrade:* Publish serialized `NotificationPushEvent` / `TaskCommentPushEvent` messages to **Redis Pub/Sub** (or a message broker). Every replica subscribes and fans out to its local `SseEmitter` list.
- **Cross-Replica SSE Event Durability** (`NotificationSseBroker.java`)
  - *Problem:* Notification emails are persisted in `outbox_events` (see **Implemented** below), while live SSE pushes still execute in volatile memory after commit.
  - *Upgrade:* Fan out live events via Redis Pub/Sub when running multiple replicas.
- **Outbox Polling, Multi-Replica Claiming & Cloud-Native Queues (AWS)** (`OutboxRelayService.java`, `OutboxEventRepository.java`)
  - *What was already solved:* `FOR UPDATE SKIP LOCKED` prevents two replicas from claiming the same `PENDING` row at the same time (each replica locks distinct unlocked rows and marks them `PROCESSING`), and the 5-minute lease lets `recoverStuckProcessing()` reclaim work if a replica dies mid-flight.
  - *Remaining drawbacks at scale:*
    - Polling PostgreSQL every 5s adds constant read/lock traffic as replica count grows and introduces up to 5s of delivery latency.
    - **At-least-once delivery edge case:** If a replica finishes `mailSender.send(...)` and crashes *before* committing `status = SENT`, the lease expires and another replica sends the email a second time.
    - Raw SMTP (`JavaMailSender`) lacks managed deliverability, bounce/complaint handling, and high-throughput quotas.
  - *Cloud-native / AWS upgrade:* Keep writing `outbox_events` atomically in PostgreSQL (avoids dual-write bugs where DB commits but the queue publish fails), replace polling with **CDC (e.g., Debezium reading PostgreSQL WAL)** publishing into **Amazon SQS** (Visibility Timeout handles multi-worker locking + automatic retry, Dead-Letter Queue captures poison messages) or **Kafka / MSK**, deliver email through **Amazon SES**, and use **idempotency keys** (keyed by outbox event `id`) on downstream handlers where duplicate delivery matters.

#### 2. Pagination, Query Performance & Indexing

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

#### 3. Storage & Data Retention

- **Base64 Avatars in PostgreSQL** (`users.avatar_url`)
  - *Problem:* Storing data-URI images inside `users` inflates every comment, member list, and notification join payload.
  - *Upgrade:* Upload resized avatars to S3/MinIO/R2 and store only the CDN URL in `users.avatar_url`.
- **Retention & Partitioning** (`notifications`, `audit_logs`)
  - *Problem:* `SweepingService` cleans expired refresh tokens, OTPs, and processed `outbox_events`, but archived `notifications` and old `audit_logs` accumulate indefinitely.
  - *Upgrade:* Extend scheduled maintenance (under the same PostgreSQL advisory lock) to purge archived notifications older than e.g. 90 days, and consider monthly range partitioning on `audit_logs`.

#### 4. Security & Observability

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

## Implemented

### Summary

| Area | Implementation | Remaining Follow-Up (If Needed) |
|---|---|---|
| **Nginx SSE Buffering** | Dedicated `location = /api/notifications/stream` in `frontend/nginx.conf`: buffering/cache off, 30m timeout (`1800s`), 20 concurrent streams/IP (`limit_conn`) | Distributed edge limits when running multiple Nginx nodes |
| **SSE Reconnect Replay** | `Last-Event-ID` replay in `NotificationController` / `NotificationService`: replays up to 50 missed notifications; emits `resync` on overflow/invalid/unknown ID; open task comments refresh on reconnect | Comment-level change log only if offline comment diffs without refetch are needed |
| **SSE Connection Caps** | Per-user cap (3) in `NotificationSseBroker` (4th tab replaces oldest with `event: replaced`) + per-IP cap (20) in Nginx | Share active-tab limits across JVM replicas via Redis |
| **Transactional Outbox (Notification Emails)** | PostgreSQL `outbox_events` table + `FOR UPDATE SKIP LOCKED` relay (`OutboxRelayService`): retries with backoff (`SENT` 24h, `FAILED` 7d cleanup) | Live SSE pushes remain in-memory (see pending section above) |
| **Async Executor Bounds** | Custom bounded `ThreadPoolTaskExecutor` (`AsyncConfig`: core 2, max 4, queue 100), graceful shutdown, MDC `requestId` propagation, SMTP socket timeouts, rejected outbox rows reset to `PENDING` | Tune pool sizes from real traffic metrics |

### Detailed Implementation Notes

- **Dedicated Nginx SSE Proxy Block** (`frontend/nginx.conf`)
  - `/api/notifications/stream` now has its own `location = /api/notifications/stream` block before `location /api/` with `proxy_buffering off`, `proxy_cache off`, `Connection ''`, `proxy_read_timeout 1800s`, `proxy_send_timeout 1800s`, and `limit_conn sse_conn_limit 20` (HTTP `429` on overflow).
- **`Last-Event-ID` Replay & Open-Task Comment Refresh** (`NotificationController.java`, `NotificationService.java`, `client.js`, `App.jsx`, `Inspector.jsx`)
  - `NotificationController.stream` reads `Last-Event-ID` and replays up to `app.sse.replay-max-events` (50) missed non-archived notifications in chronological order. Invalid, unknown, archived, cross-user, or >50-missed reconnects emit `event: resync` so the client reloads its inbox. Open task comments in `Inspector.jsx` also auto-refresh on reconnect.
- **SSE Connection Caps** (`NotificationSseBroker.java`, `frontend/nginx.conf`)
  - `NotificationSseBroker` enforces `app.sse.max-connections-per-user=3` per user (evicting the oldest stream with `event: replaced` before completing it so the old tab stops reconnecting). Nginx additionally caps active streams at 20 per IP.
- **Transactional Outbox Pattern (Notification Emails)** (`NotificationEventListener.java`, `OutboxRelayService.java`, `V17__create_outbox_events_table.sql`, `SweepingService.java`)
  - Notification email jobs (task assignments and manager promotions/creations) are written to `outbox_events` (1 row per recipient) **inside the same database transaction** as the domain write. `OutboxRelayService` claims due rows with `SELECT ... FOR UPDATE SKIP LOCKED`, marks them `PROCESSING` with a 5-minute lease, releases the DB connection before SMTP I/O, retries up to 5 times (`30s → 2m → 10m → 30m → 2h`), and marks permanently failing rows `FAILED`. `SweepingService` purges `SENT` rows after 24h and `FAILED` rows after 7d.
  - Signup OTP emails remain synchronous so users immediately see delivery failures for 5-minute codes.
- **Bounded `@Async` Executor** (`AsyncConfig.java`)
  - Dedicated `emailTaskExecutor` (`ThreadPoolTaskExecutor`: core 2, max 4, queue 100, 30s graceful shutdown, MDC `requestId` propagation, and Jakarta Mail 10s connect / 15s read/write timeouts). Rejected outbox jobs are logged and reset to `PENDING` without burning a retry attempt.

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
app.sse.max-connections-per-user=3
app.sse.replay-max-events=50

app.outbox.relay-enabled=true
app.outbox.poll-interval-ms=5000
app.outbox.batch-size=20
app.outbox.max-attempts=6
app.outbox.retry-delays-seconds=30,120,600,1800,7200
app.outbox.processing-lease-seconds=300
app.outbox.sent-retention=24h
app.outbox.failed-retention=7d

app.async.email.core-pool-size=2
app.async.email.max-pool-size=4
app.async.email.queue-capacity=100
app.async.email.await-termination-seconds=30

spring.mail.properties.mail.smtp.connectiontimeout=10000
spring.mail.properties.mail.smtp.timeout=15000
spring.mail.properties.mail.smtp.writetimeout=15000
```
