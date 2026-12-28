# Architecture Tradeoffs, Drawbacks & Roadmap

This document catalogs the known architectural drawbacks, scaling bottlenecks, and reliability gaps in **Managable**, along with the concrete production upgrades planned for future iterations.

Pending items appear at the top; completed improvements are listed at the bottom.

---

## Pending / Not Yet Implemented

### Executive Summary

| Area | Current Implementation | Drawback at Scale | Target Production Upgrade | Priority |
|---|---|---|---|---|
| **Outbox Polling & Cloud-Native Delivery** | `OutboxRelayService` polls PostgreSQL every 5s (`FOR UPDATE SKIP LOCKED` + 5m lease) and sends via raw SMTP (`JavaMailSender`) | Periodic DB polling adds read/lock load & up to 5s latency across many replicas; raw SMTP lacks bounce/reputation management; crash between SMTP accept and DB `SENT` update can cause at-least-once duplicate sends | Stream `outbox_events` via PostgreSQL WAL / CDC (e.g., Debezium) into Kafka (with DLT) or Amazon SQS (Visibility Timeout + DLQ), deliver via AWS SES, and use idempotency keys | Medium |
| **Observability (Grafana Dashboards — Partial)** | Management port 8090, Prometheus + Alertmanager running locally, Grafana provisioning/dashboard JSON written and validated | Grafana image not yet pulled or visually verified end-to-end (paused to conserve bandwidth) | Pull `grafana/grafana` (or `grafana/grafana-oss`) and verify provisioned dashboard + live alert firing | Medium |

---

### Detailed Findings & Upgrade Paths

#### 1. Outbox Polling & Event Streaming

- **Outbox Polling, Multi-Replica Claiming & Cloud-Native Queues** (`OutboxRelayService.java`, `OutboxEventRepository.java`)
  - *What was already solved:* `FOR UPDATE SKIP LOCKED` prevents two replicas from claiming the same `PENDING` row at the same time (each replica locks distinct unlocked rows and marks them `PROCESSING`), and the 5-minute lease lets `recoverStuckProcessing()` reclaim work if a replica dies mid-flight.
  - *Remaining drawbacks at scale:*
    - Polling PostgreSQL every 5s adds constant read/lock traffic as replica count grows and introduces up to 5s of delivery latency.
    - **At-least-once delivery edge case:** If a replica finishes `mailSender.send(...)` and crashes *before* committing `status = SENT`, the lease expires and another replica sends the email a second time.
    - Raw SMTP (`JavaMailSender`) lacks managed deliverability, bounce/complaint handling, and high-throughput quotas.
  - *Cloud-native / AWS upgrade:* Keep writing `outbox_events` atomically in PostgreSQL (avoids dual-write bugs where DB commits but the queue publish fails), replace polling with **CDC (e.g., Debezium reading PostgreSQL WAL)** publishing into **Amazon SQS** (Visibility Timeout handles multi-worker locking + automatic retry, Dead-Letter Queue captures poison messages) or **Kafka / MSK**, deliver email through **Amazon SES**, and use **idempotency keys** (keyed by outbox event `id`) on downstream handlers where duplicate delivery matters.

#### 2. Storage & Data Retention

- **Audit Log Partitioning at Extreme Scale** (`audit_logs`)
  - *Note:* Nightly retention deletes are now implemented (see **Implemented** below). Consider monthly range partitioning on `audit_logs` only if row volume grows into tens of millions.

#### 3. Security & Observability

- **Grafana Dashboard Pull & Verification (Partial)**
  - *Note:* Dedicated management port `8090`, Prometheus (`:9090`), Alertmanager (`:9093`), all 13 alert rules, and Grafana provisioning/dashboard JSON are written and validated. Pulling the `grafana/grafana` image and visually verifying the live dashboard are paused to conserve network bandwidth.

---

## Implemented

### Summary

| Area | Implementation | Remaining Follow-Up (If Needed) |
|---|---|---|
| **Nginx SSE Buffering** | Dedicated `location = /api/notifications/stream` in `frontend/nginx.conf`: buffering/cache off, 30m timeout (`1800s`), 20 concurrent streams/IP (`limit_conn`) | Distributed edge limits when running multiple Nginx nodes |
| **SSE Reconnect Replay** | `Last-Event-ID` replay in `NotificationController` / `NotificationService`: replays up to 50 missed notifications; emits `resync` on overflow/invalid/unknown ID; open task comments refresh on reconnect | Comment-level change log only if offline comment diffs without refetch are needed |
| **SSE Connection Caps** | Global per-user cap (3) via atomic Redis Lua registry + cross-replica `event: replaced` eviction (local cap fallback if Redis is unreachable) + per-IP cap (20) in Nginx | Distributed edge limits when running multiple Nginx nodes |
| **Multi-Instance SSE (Redis Pub/Sub)** | Clean Architecture ports (`SseEventPublisher`, `SseConnectionRegistry`, `SseLocalDelivery`) with Redis Pub/Sub adapters (`notifications`, `comments`, `evictions`), `LocalSseEmitterStore`, `SseMetrics`, graceful local fallback on Redis errors, and optional 2-replica `docker-compose.scale.yml` | In-flight Pub/Sub pushes are best-effort; reconnect replay via `Last-Event-ID` covers missed persisted notifications |
| **Avatar File Storage (AWS S3 SDK v2 + MinIO)** | Clean Architecture `AvatarStorage` port + `S3AvatarStorage` adapter (protected by `avatar-storage` Resilience4j circuit breaker), pure-JDK `AvatarImageProcessor` (256×256 JPEG sanitizer stripping EXIF), `POST/DELETE /auth/me/avatar`, immutable UUID keys (`/avatars/...` proxied via Vite/Nginx), non-fatal `DEGRADED` health indicator, and `cgr.dev/chainguard/minio` in Compose/Testcontainers | Swap env vars to point at real AWS S3 / Cloudflare R2 + CDN in production |
| **Immediate JWT Revocation (Redis)** | Clean Architecture `AccessTokenRevocationStore` port + `RedisAccessTokenRevocationStore` adapter (1-round-trip `MGET` checking `jti` denylist + millisecond `revoked-before` user timestamp), fail-open `auth-revocation` Resilience4j circuit breaker, idempotent `POST /auth/logout`, `POST /auth/logout-all`, refresh-token theft revocation, and `DEGRADED` health reporting | Role-demotion hook when an admin role-management endpoint is added |
| **Distributed Rate Limiting (Redis Lua Token Bucket)** | Clean Architecture `RateLimiter` port + `RedisRateLimiter` adapter (atomic Lua token bucket in 1 round-trip), spoof-resistant `ClientIpResolver`, `auth`/`api` tiers, `RateLimitFilter` emitting RFC 7807 `429` + `X-RateLimit-*`/`Retry-After` headers, fail-open `rate-limiter` Resilience4j circuit breaker, `DEGRADED` health reporting, and Nginx tuned as a coarse outer DDoS shield (~3× headroom) | Optional per-user quota tiering if authenticated burst fairness is needed |
| **Transactional Outbox (Notification Emails)** | PostgreSQL `outbox_events` table + `FOR UPDATE SKIP LOCKED` relay (`OutboxRelayService`): retries with backoff (`SENT` 24h, `FAILED` 7d cleanup) | Live SSE pushes remain in-memory (see pending section above) |
| **Async Executor Bounds** | Custom bounded `ThreadPoolTaskExecutor` (`AsyncConfig`: core 2, max 4, queue 100), graceful shutdown, MDC `requestId` propagation, SMTP socket timeouts, rejected outbox rows reset to `PENDING` | Tune pool sizes from real traffic metrics |
| **Activity Log Indexing** | First-class nullable `audit_logs.project_id` column (`V18`) with backfill and partial index `(project_id, created_at DESC, id DESC) WHERE project_id IS NOT NULL` | Monthly partitioning as table grows (see pending section) |
| **Mention Member Loading** | `ProjectMemberSummary(id, username, email)` projection and `findMemberIds` used in `TaskCommentService` / `MentionParser` | — |
| **Cursor (Keyset) Pagination** | Opaque Base64URL `(createdAt, id)` cursor pagination (`CursorCodec`) across notifications, comments, and project activity with composite indexes (`V19`) | — |
| **Client Boot Member Fan-Out** | Lazy cached `ensureProjectMembers(projectId)` in `App.jsx` (0 member calls on login) + `assigneeUsername` included on `TaskResponse` | — |
| **Project Search & Boot Hydration** | Paginated `GET /api/projects` with `pg_trgm` partial name search (`V20`) and batch task/member counts; `GET /api/tasks/summary`, view-scoped task loading, and debounced server-backed `Ctrl+K` palette search | — |
| **Notifications Package Layout** | Organized `com.example.demo.notifications` into `dto/`, `entity/`, `enums/`, `events/`, `exceptions/`, `repository/`, and `service/` | — |
| **Table Growth & Retention** | Targeted indexes (`V21`) on `notifications(archived_at) WHERE archived_at IS NOT NULL` and `audit_logs(created_at)`; nightly `SweepingService` deletes archived notifications >90d and `audit_logs` >180d under the existing advisory lock | Monthly `audit_logs` range partitioning only if table volume reaches tens of millions of rows |
| **Built-in Application Metrics** | `micrometer-registry-prometheus`, dedicated internal management port `8090` (HTTP latency histograms enabled), `/actuator/metrics` restricted to `ROLE_ADMIN`, and `/actuator/prometheus` isolated to port `8090` | — |
| **Observability Stack (Prometheus, Alertmanager & Grafana)** | Provisioned `monitoring/` stack (`prometheus.yml`, `prometheus.scale.yml`, `prometheus.local.yml`, 9 alerting rules in `alerts.yml`, `alertmanager.yml` with inhibition rules, and auto-provisioned Grafana **Managable — Production Overview** dashboard) wired into Docker Compose (`:9090`, `:9093`, `:3000`) | Configs & Prometheus/Alertmanager done; Grafana pull/UI verification pending (see Pending section above). Add Slack/Discord/email webhook credentials in `alertmanager.yml` for production paging |

### Detailed Implementation Notes

- **Dedicated Nginx SSE Proxy Block** (`frontend/nginx.conf`)
  - `/api/notifications/stream` now has its own `location = /api/notifications/stream` block before `location /api/` with `proxy_buffering off`, `proxy_cache off`, `Connection ''`, `proxy_read_timeout 1800s`, `proxy_send_timeout 1800s`, and `limit_conn sse_conn_limit 20` (HTTP `429` on overflow).
- **`Last-Event-ID` Replay & Open-Task Comment Refresh** (`NotificationController.java`, `NotificationService.java`, `client.js`, `App.jsx`, `Inspector.jsx`)
  - `NotificationController.stream` reads `Last-Event-ID` and replays up to `app.sse.replay-max-events` (50) missed non-archived notifications in chronological order. Invalid, unknown, archived, cross-user, or >50-missed reconnects emit `event: resync` so the client reloads its inbox. Open task comments in `Inspector.jsx` also auto-refresh on reconnect.
- **Multi-Instance SSE & Global Connection Cap** (`NotificationSseBroker.java`, `LocalSseEmitterStore.java`, `SseMetrics.java`, `notifications/sse/port/*`, `notifications/infrastructure/redis/*`, `docker-compose.scale.yml`, `frontend/nginx.scale.conf`)
  - Refactored SSE behind Clean Architecture ports (`SseEventPublisher`, `SseConnectionRegistry`, `SseLocalDelivery`) so all Redis dependencies live solely inside `notifications/infrastructure/redis/`, enabling future migration to AWS adapters with zero changes to the broker or emitter store.
  - `RedisSseEventPublisher` and `RedisSseMessageListener` use fixed shared Redis Pub/Sub channels (`managable:sse:notifications`, `managable:sse:comments`, `managable:sse:evictions`) with Jackson 3 (`tools.jackson.databind.ObjectMapper`) serialization. If Redis publish fails, `NotificationSseBroker` logs the error and falls back to local replica delivery (other replicas catch up via `Last-Event-ID` PostgreSQL replay).
  - `RedisSseConnectionRegistry` enforces `app.sse.max-connections-per-user=3` **globally across replicas** using an atomic Lua script with a per-user monotonic counter (`INCR`) for strict FIFO ordering and per-connection TTL leases (`app.sse.redis.connection-lease-seconds=90`) refreshed via pipelined `EXPIRE` on every 25s heartbeat so crashed replicas auto-heal. Opening a 4th tab broadcasts an eviction command so the owning replica emits `event: replaced` and closes the oldest stream. If Redis is unreachable, cap enforcement degrades gracefully to local replica tracking.
  - Added pre-registered metrics: `sse.redis.published` (`channel=...`), `sse.redis.received` (`channel=...`), `sse.redis.publish.errors` (`channel=...`), `sse.redis.receive.errors`, `sse.redis.registry.errors`, `sse.redis.reconciliations`, and `sse.redis.health` (`1=UP, 0=DEGRADED`), plus Resilience4j `resilience4j_circuitbreaker_*` metrics.
  - **Resilience4j Circuit Breaker & Automatic Recovery Reconciliation** (`ResilienceConfig.java`, `SseRedisConfig.java`, `RedisSseEventPublisher.java`, `RedisSseConnectionRegistry.java`, `NotificationSseBroker.java`, `LocalSseEmitterStore.java`, `SseRedisHealthIndicator.java`):
    - Shared `CircuitBreakerRegistry` (`ResilienceConfig`) bound to Micrometer (`TaggedCircuitBreakerMetrics`) so Redis today and future external services (SMTP, S3/MinIO, Kafka) share consistent circuit breaking.
    - The `sse-redis` circuit breaker short-circuits outages in 0ms to local replica delivery/cap enforcement instead of waiting on the 3s Redis socket timeout.
    - `RedisMessageListenerContainer` uses a 2s recovery interval (`setRecoveryInterval(2000L)`).
    - A Redis cluster epoch key (`managable:sse:epoch`) detects silent Redis restarts/flushes during the 25s heartbeat (`refreshLeases` returns `false`). On recovery from either an outage (`needsReconcile=true`) or a silent restart, each replica re-registers live local tabs (FIFO order), enforces global evictions, and broadcasts `event: resync` (`{"reason": "redis_recovered"}`) so open browser streams silently reload missed inbox notifications without disconnecting.
    - Spring Boot's fatal Redis health check is disabled (`management.health.redis.enabled=false`) and replaced by `SseRedisHealthIndicator`, which reports custom status `DEGRADED` mapped to **HTTP `200`** (PostgreSQL `DOWN` still returns HTTP `503`). `management.endpoint.health.show-details=when_authorized` + `roles=ADMIN` keeps public `/actuator/health` minimal while giving admins full `components.sseRedis` diagnostics.
  - Added optional `docker-compose.scale.yml` + `frontend/nginx.scale.conf` to run 2 backend replicas (`:8080`, `:8081`) behind Nginx (`:5173`).
- **Avatar File Storage (AWS S3 SDK v2 + MinIO)** (`storage/port/AvatarStorage.java`, `storage/AvatarImageProcessor.java`, `storage/AvatarStorageMetrics.java`, `storage/infrastructure/s3/*`, `auth/service/AvatarService.java`, `AuthController.java`, `ProfileSheet.jsx`)
  - Replaced Base64 data URLs on `PUT /auth/me` with dedicated `POST /auth/me/avatar` (multipart) and `DELETE /auth/me/avatar` endpoints; `PUT /auth/me` updates only `username` and `bio` so clients cannot inject Base64 blobs or external tracking URLs or accidentally wipe stored avatars.
  - `AvatarImageProcessor` validates real image bytes (max 2 MB, max 10,000×10,000 source pixels), center-crops onto a white 256×256 RGB canvas (handling transparent PNGs cleanly), and re-encodes as JPEG (quality `0.88`) to strip all EXIF/GPS metadata.
  - `AvatarService` uploads to object storage **outside any DB transaction** (never holds a HikariCP connection during S3 I/O), updates `users.avatar_url` in a short `TransactionTemplate`, performs compensating deletion if the DB update fails, and deletes the previous managed object best-effort after commit.
  - `S3AvatarStorage` uses the real AWS S3 Java SDK v2 pointed at `cgr.dev/chainguard/minio:latest` locally (with lazy non-fatal bucket creation and public-read policy scoped strictly to `avatars/*`). Every upload gets a fresh UUID key (`avatars/<userId>/<uuid>.jpg`) with `Cache-Control: public, max-age=31536000, immutable` — zero stale avatars and 1-year browser caching, proxied same-origin at `/avatars/...` by Vite and Nginx.
  - Protected by the `avatar-storage` Resilience4j circuit breaker (returning RFC 7807 `503` on active upload failure while keeping profile text edits and the rest of the app working) and monitored via `AvatarStorageHealthIndicator` (`UP`/`DEGRADED` HTTP `200`, `ROLE_ADMIN` details) and `storage_avatars_*` Prometheus metrics.
- **Immediate JWT Revocation (Redis Denylist + User Timestamp)** (`auth/revocation/*`, `auth/infrastructure/redis/*`, `JwtService.java`, `JwtConfig.java`, `SecurityConfig.java`, `AuthController.java`, `AuthService.java`, `RefreshTokenService.java`)
  - Every minted access JWT carries a unique `jti` UUID and millisecond `iat_ms` claim (avoiding whole-second `iat` ambiguity during same-second logout-all + re-login).
  - Single-device `POST /auth/logout` denylists only that device's `jti` (`TTL = remaining expiry + 60s skew buffer`) so other devices stay signed in. `SecurityConfig` skips filter-level Bearer auth strictly on `/auth/logout` so repeating logout with an expired or already-revoked token remains idempotent (`204`).
  - `POST /auth/logout-all` and refresh-token reuse detection (`RefreshTokenService`) set a per-user millisecond `revoked-before` timestamp (`TTL = 15m + 60s skew buffer`) invalidating every existing access token immediately while letting subsequent logins succeed right away.
  - Validation checks both keys in **1 Redis `MGET` round-trip** inside `JwtRevocationValidator` (`DelegatingOAuth2TokenValidator`), protected by the `auth-revocation` Resilience4j circuit breaker with **fail-open** fallback (keeping signature/expiry/role validation active, incrementing `auth.revocation.fail_open`, and reporting `DEGRADED` HTTP `200` via `AuthRevocationHealthIndicator`).
- **Distributed Rate Limiting (Redis Lua Token Bucket)** (`ratelimit/port/*`, `ratelimit/*`, `ratelimit/infrastructure/redis/*`, `SecurityConfig.java`, `frontend/nginx.conf`, `frontend/nginx.scale.conf`)
  - Clean Architecture `RateLimiter` port isolates `RedisRateLimiter` (atomic Lua token bucket storing `{tokens, ts}` in a Redis Hash with `PEXPIRE` so idle IP keys expire automatically, 1 round-trip per request) and the `rate-limiter` Resilience4j circuit breaker from `RateLimitFilter` and core resolvers.
  - Two client-IP tiers: `auth` (`/auth/login`, `/auth/signup`, `/auth/otp/*`: capacity `10`, refill `10/1m`) and `api` (`/api/**` + remaining `/auth/**`: capacity `60`, refill `10/1s`). `ClientIpResolver` validates IP literals (no DNS lookups), ignores forwarded headers from non-private remote addresses, and traverses `X-Forwarded-For` right-to-left to defeat client-spoofed leftmost entries.
  - `RateLimitFilter` runs once inside `SecurityFilterChain` (before `BearerTokenAuthenticationFilter`, after `RequestIdFilter` and `CorsFilter`), bypasses `OPTIONS` preflight, docs, Actuator, and the dedicated management port `8090`, exposes `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`, and `Retry-After` in CORS, and renders RFC 7807 `429 Too Many Requests` (`application/problem+json`).
  - Fails open when Redis errors or `rate-limiter` is `OPEN`, incrementing `ratelimit.requests{outcome="fail_open"}` and reporting `DEGRADED` HTTP `200` via `RateLimitHealthIndicator` (`ROLE_ADMIN` details). Nginx `limit_req_zone` remains as a coarse outer DDoS shield (`auth_limit: 30r/m burst=20`, `api_limit: 30r/s burst=60`).
- **SSE Connection Caps** (`LocalSseEmitterStore.java`, `RedisSseConnectionRegistry.java`, `frontend/nginx.conf`)
  - Enforces `app.sse.max-connections-per-user=3` globally across replicas via Redis (evicting the oldest stream with `event: replaced` before completing it so the old tab stops reconnecting). Nginx additionally caps active streams at 20 per IP.
- **Transactional Outbox Pattern (Notification Emails)** (`NotificationEventListener.java`, `OutboxRelayService.java`, `V17__create_outbox_events_table.sql`, `SweepingService.java`)
  - Notification email jobs (task assignments and manager promotions/creations) are written to `outbox_events` (1 row per recipient) **inside the same database transaction** as the domain write. `OutboxRelayService` claims due rows with `SELECT ... FOR UPDATE SKIP LOCKED`, marks them `PROCESSING` with a 5-minute lease, releases the DB connection before SMTP I/O, retries up to 5 times (`30s → 2m → 10m → 30m → 2h`), and marks permanently failing rows `FAILED`. `SweepingService` purges `SENT` rows after 24h and `FAILED` rows after 7d.
  - Signup OTP emails remain synchronous so users immediately see delivery failures for 5-minute codes.
- **Bounded `@Async` Executor** (`AsyncConfig.java`)
  - Dedicated `emailTaskExecutor` (`ThreadPoolTaskExecutor`: core 2, max 4, queue 100, 30s graceful shutdown, MDC `requestId` propagation, and Jakarta Mail 10s connect / 15s read/write timeouts). Rejected outbox jobs are logged and reset to `PENDING` without burning a retry attempt.
- **Table Growth & Retention** (`V21__add_retention_cleanup_indexes.sql`, `SweepingService.java`, `NotificationRepository.java`, `AuditLogRepository.java`)
  - Nightly 03:00 maintenance (under `pg_try_advisory_xact_lock(424242L)`) now purges archived `notifications` older than `app.retention.archived-notifications` (90d) and `audit_logs` older than `app.retention.audit-logs` (180d). Active (unarchived) read and unread inbox notifications are untouched.
  - Partial index `idx_notifications_archived_at` covers only archived rows so active inbox writes are unaffected, and `idx_audit_logs_created_at` keeps range deletes fast.
- **Built-in Application Metrics & Observability Stack** (`pom.xml`, `SecurityConfig.java`, `application.properties`, `monitoring/*`, `docker-compose.yml`, `docker-compose.scale.yml`, `docker-compose.monitoring-local.yml`)
  - Isolated Actuator onto dedicated internal management port `8090` (`management.server.port=${MANAGEMENT_SERVER_PORT:8090}`) — never proxied through Nginx or published on the host in Compose. `SecurityConfig` permits unauthenticated `/actuator/prometheus` scraping strictly on the management port while keeping `/actuator/metrics/**` restricted to `ROLE_ADMIN` and `/actuator/health` component details restricted to `ROLE_ADMIN`.
  - Enabled `management.metrics.distribution.percentiles-histogram.http.server.requests=true` so Prometheus/Grafana compute real p95/p99 HTTP request latency.
  - Added `monitoring/prometheus/` (`prometheus.yml` for single-replica, `prometheus.scale.yml` for 2-replica, `prometheus.local.yml` for IntelliJ dev via `docker-compose.monitoring-local.yml`, and `alerts.yml` with 13 alert rules covering app down, Redis/MinIO/auth-revocation/rate-limiter degraded & circuit breakers open, outbox email failures/pool rejections, high HTTP 5xx rate, and HikariCP pressure).
  - Added `monitoring/alertmanager/alertmanager.yml` (grouping by `alertname`/`job`, severity routing, and inhibition suppressing noisy warning alerts when `ManagableAppDown` fires).
  - Added auto-provisioned Grafana datasource + **Managable — Production Overview** dashboard (`monitoring/grafana/`).
  - Pre-registered pure in-memory metrics (zero DB queries during scrapes): `sse.emitters.active`, `sse.emitters.users.active`, `sse.emitters.evicted`, `sse.emitters.send.errors`, `sse.replays` (`outcome=replayed|resync`), `sse.redis.*`, `storage.avatars.*`, `resilience4j_circuitbreaker_*`, `notifications.created` (`type=...`), `comments.created`, `notifications.email.sent`, `notifications.email.retries`, `notifications.email.failures`, `notifications.email.pool.rejected`, `outbox.events.recovered`, and `sweep.deleted` (`target=...`). Note: OpenMetrics/Prometheus strips the reserved `_created` suffix, exporting `notifications.created` and `comments.created` as `notifications_total` and `comments_total` on `/actuator/prometheus`.

---

## Configuration Knobs Already Externalized

The following bounds are controlled via `src/main/resources/application.properties` (and overridable via Spring Boot environment variables):

```properties
app.pagination.notifications.default-size=20
app.pagination.notifications.max-size=50
app.pagination.comments.default-size=20
app.pagination.comments.max-size=50
app.pagination.activity.default-size=20
app.pagination.activity.max-size=50
app.comments.notification-snippet-max-length=160
app.sse.emitter-timeout-ms=1800000
app.sse.heartbeat-interval-ms=25000
app.sse.max-connections-per-user=3
app.sse.replay-max-events=50
app.sse.redis.channels.notifications=managable:sse:notifications
app.sse.redis.channels.comments=managable:sse:comments
app.sse.redis.channels.evictions=managable:sse:evictions
app.sse.redis.key-prefix=managable:sse
app.sse.redis.connection-lease-seconds=90
app.sse.redis.circuit-breaker.minimum-number-of-calls=3
app.sse.redis.circuit-breaker.sliding-window-size=6
app.sse.redis.circuit-breaker.failure-rate-threshold=50
app.sse.redis.circuit-breaker.wait-duration-in-open-state=15s
app.sse.redis.circuit-breaker.permitted-number-of-calls-in-half-open-state=2

management.server.port=${MANAGEMENT_SERVER_PORT:8090}
management.metrics.distribution.percentiles-histogram.http.server.requests=true
management.health.redis.enabled=false
management.endpoint.health.show-details=when_authorized
management.endpoint.health.roles=ADMIN
management.endpoint.health.status.order=down,out-of-service,degraded,up,unknown
management.endpoint.health.status.http-mapping.degraded=200

spring.servlet.multipart.max-file-size=2MB
spring.servlet.multipart.max-request-size=3MB
app.storage.avatars.max-size-bytes=2097152
app.storage.avatars.dimension-px=256
app.storage.s3.endpoint=${APP_STORAGE_S3_ENDPOINT:http://localhost:9000}
app.storage.s3.region=${APP_STORAGE_S3_REGION:us-east-1}
app.storage.s3.bucket=${APP_STORAGE_S3_BUCKET:managable-avatars}
app.storage.s3.path-style-access=${APP_STORAGE_S3_PATH_STYLE_ACCESS:true}
app.storage.s3.public-base-url=${APP_STORAGE_S3_PUBLIC_BASE_URL:/avatars}
app.storage.s3.auto-create-bucket=${APP_STORAGE_S3_AUTO_CREATE_BUCKET:true}
app.storage.s3.circuit-breaker.minimum-number-of-calls=3
app.storage.s3.circuit-breaker.sliding-window-size=6
app.storage.s3.circuit-breaker.failure-rate-threshold=50
app.storage.s3.circuit-breaker.wait-duration-in-open-state=15s
app.storage.s3.circuit-breaker.permitted-number-of-calls-in-half-open-state=2

app.auth.revocation.key-prefix=managable:auth:revoked
app.auth.revocation.clock-skew-buffer=60s
app.auth.revocation.circuit-breaker.minimum-number-of-calls=3
app.auth.revocation.circuit-breaker.sliding-window-size=6
app.auth.revocation.circuit-breaker.failure-rate-threshold=50
app.auth.revocation.circuit-breaker.wait-duration-in-open-state=15s
app.auth.revocation.circuit-breaker.permitted-number-of-calls-in-half-open-state=2

app.ratelimit.enabled=${APP_RATELIMIT_ENABLED:true}
app.ratelimit.trust-private-proxies=${APP_RATELIMIT_TRUST_PRIVATE_PROXIES:true}
app.ratelimit.auth.capacity=${APP_RATELIMIT_AUTH_CAPACITY:10}
app.ratelimit.auth.refill-tokens=${APP_RATELIMIT_AUTH_REFILL_TOKENS:10}
app.ratelimit.auth.refill-period=${APP_RATELIMIT_AUTH_REFILL_PERIOD:1m}
app.ratelimit.api.capacity=${APP_RATELIMIT_API_CAPACITY:60}
app.ratelimit.api.refill-tokens=${APP_RATELIMIT_API_REFILL_TOKENS:10}
app.ratelimit.api.refill-period=${APP_RATELIMIT_API_REFILL_PERIOD:1s}
app.ratelimit.redis.key-prefix=managable:ratelimit
app.ratelimit.redis.circuit-breaker.minimum-number-of-calls=3
app.ratelimit.redis.circuit-breaker.sliding-window-size=6
app.ratelimit.redis.circuit-breaker.failure-rate-threshold=50
app.ratelimit.redis.circuit-breaker.wait-duration-in-open-state=15s
app.ratelimit.redis.circuit-breaker.permitted-number-of-calls-in-half-open-state=2

spring.data.redis.host=${SPRING_DATA_REDIS_HOST:localhost}
spring.data.redis.port=${SPRING_DATA_REDIS_PORT:6379}
spring.data.redis.timeout=3s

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

app.retention.archived-notifications=90d
app.retention.audit-logs=180d

spring.mail.properties.mail.smtp.connectiontimeout=10000
spring.mail.properties.mail.smtp.timeout=15000
spring.mail.properties.mail.smtp.writetimeout=15000
```
