# Design Patterns, Clean Architecture & SOLID Reference

An interview-ready catalog of the **Clean Architecture**, **SOLID**, **Gang of Four (GoF)**, and **distributed-systems reliability** patterns actually implemented in **Managable**, mapped to real classes and methods in this repository.

---

## Quick-Reference Cheat Sheet

| Pattern | Category | Primary Classes | Problem Solved |
|---|---|---|---|
| **Ports & Adapters (Hexagonal)** | Architecture | `notifications/sse/port/*` ↔ `notifications/infrastructure/redis/*`; `storage/port/AvatarStorage` ↔ `storage/infrastructure/s3/*`; `auth/revocation/port/AccessTokenRevocationStore` ↔ `auth/infrastructure/redis/*`; `ratelimit/port/RateLimiter` ↔ `ratelimit/infrastructure/redis/*` | Keeps SSE, storage, JWT revocation, and rate limiting decoupled from Redis/AWS SDKs |
| **Adapter** | GoF Structural | `RedisSseEventPublisher`, `RedisSseConnectionRegistry`, `RedisSseMessageListener`, `S3AvatarStorage`, `RedisAccessTokenRevocationStore`, `RedisRateLimiter`, `AppUserDetails` / `AppUserDetailsService` | Translates external SDKs (Redis, AWS S3 v2, Spring Security) to internal contracts |
| **Observer / Event-Driven** | GoF Behavioral | `AuditEvent` → `AuditLogService`, `InAppNotificationEventListener`, `NotificationEventListener`; `NotificationPushEvent` / `TaskCommentPushEvent` → `NotificationSseBroker` | Decouples domain mutations from auditing, inbox writes, emails, and live SSE |
| **Decorator** | GoF Structural | `AsyncConfig.mdcTaskDecorator()`, Resilience4j `CircuitBreaker` in `RedisSseEventPublisher` / `RedisSseConnectionRegistry` | Adds MDC correlation propagation and circuit breaking without polluting core logic |
| **Chain of Responsibility** | GoF Behavioral | `RequestIdFilter`, `RateLimitFilter`, `SecurityFilterChain`, `HandlerExceptionResolver`, `ApiExceptionHandler`, `DelegatingOAuth2TokenValidator` (`JwtTimestampValidator` + `JwtRevocationValidator`) | Composes cross-cutting request validation, rate limiting, auth, revocation, tracing, and error handling |
| **Facade** | GoF Structural | `NotificationSseBroker`, `AuthService` | Hides multi-component orchestration behind a simple API for controllers |
| **Factory Method / Static Factory** | GoF Creational | DTO `of(...)` mappers, `LocalSseEmitterStore` `LongFunction<SseEmitter>` factory, `CircuitBreakerRegistry.circuitBreaker(...)` | Encapsulates construction and enables deterministic testing without reflection |
| **Builder** | GoF Creational | `@Builder` entities (`User`, `AuditLog`, `OutboxEvent`, `RefreshToken`), `JwtClaimsSet.builder()`, `ResponseCookie.from(...)`, `SseEmitter.event()`, `CircuitBreakerConfig.custom()`, `Health.status(...)` | Readable, immutable-friendly construction for multi-field objects |
| **Strategy / Policy** | GoF Behavioral | `SseEventPublisher`, `SseConnectionRegistry`, `PasswordEncoder`, `Clock`, `ProjectSecurity`, `TaskSecurity` | Swappable algorithms/policies for testing, security, and infrastructure migration |
| **Repository** | Enterprise / DDD | `TaskRepository`, `ProjectRepository`, `NotificationRepository`, `OutboxEventRepository`, `AuditLogRepository`, `RefreshTokenRepository`, `UserRepository` + projections | Abstracts SQL/JPA persistence and returns slim projections (`ProjectMemberSummary`, `ProjectTaskCounts`) |
| **Proxy (Spring AOP)** | GoF Structural | `@Transactional`, `@TransactionalEventListener`, `@PreAuthorize`, `@Scheduled` (`SelfInvocationTransactionDemoTest`) | Transparently adds transactions, auth checks, and scheduling around beans |
| **Transactional Outbox + Lease Recovery** | Distributed Systems | `NotificationEventListener`, `OutboxRelayService`, `OutboxEventRepository` | Eliminates dual-write bugs and enables multi-replica email delivery without duplicate claims |
| **Circuit Breaker + Graceful Degradation** | Reliability | `ResilienceConfig`, `SseRedisConfig`, `RedisSseEventPublisher`, `RedisSseConnectionRegistry`, `NotificationSseBroker` | Fails fast (0ms) on Redis outages and falls back to local replica delivery |
| **Epoch-Based Reconciliation + Resync** | Distributed Systems | `RedisSseConnectionRegistry`, `NotificationSseBroker.reconcileWithRegistry(...)`, `LocalSseEmitterStore.sendResyncAll(...)` | Detects silent Redis restarts/outages, restores global cap, and silently resyncs clients |
| **Atomic Scripted State Machine (Lua)** | Concurrency | `REGISTER_LUA` in `RedisSseConnectionRegistry` | Executes prune, sequence `INCR`, ZSET add, and FIFO eviction atomically in 1 round-trip |
| **Distributed Leader Lock** | Distributed Systems | `SweepingService.sweep()` (`pg_try_advisory_xact_lock(424242L)`) | Ensures only one replica runs nightly retention cleanup |
| **Non-Fatal Degraded Health** | Observability | `SseRedisHealthIndicator`, `AvatarStorageHealthIndicator`, `AuthRevocationHealthIndicator`, `RateLimitHealthIndicator` (`DEGRADED` → HTTP `200`, `ROLE_ADMIN` details) | Keeps load balancers routing traffic while alerting admins and Prometheus |
| **Non-Transactional External I/O + Compensating Cleanup** | Distributed Systems | `AvatarService` (`TransactionTemplate` + `deleteQuietly`) | Never holds a DB connection during S3 upload and deletes orphan objects if DB write fails |
| **Server-Side Media Sanitization** | Security | `AvatarImageProcessor` (`ImageIO` decode + 256×256 JPEG re-encode) | Rejects spoofed files and strips EXIF/GPS metadata before storage |
| **Management Plane Isolation** | Security / Cloud-Native | `application.properties` (`management.server.port=8090`), `SecurityConfig.prometheusOnManagementPort` | Keeps Prometheus scraping off the public app port/Nginx while requiring no short-lived user JWT |
| **Provisioned Observability & Alert Inhibition** | Observability | `monitoring/prometheus/*`, `monitoring/alertmanager/alertmanager.yml`, `monitoring/grafana/*` | Zero-click reproducible dashboards + alert rules suppressing cascading warnings on app-down |
| **Dual-Key Short-TTL JWT Revocation (`MGET`)** | Security / Reliability | `JwtService`, `JwtRevocationValidator`, `RedisAccessTokenRevocationStore` | Instant per-device (`jti`) & user-wide (`iat_ms`) logout/theft revocation in 1 Redis round-trip, failing open on outage |
| **Distributed Token Bucket (Redis Lua) & Defense-in-Depth** | Security / Concurrency | `RateLimitFilter`, `ClientIpResolver`, `RateLimitPolicyResolver`, `RedisRateLimiter`, `frontend/nginx.conf` | Shared atomic quota across replicas with spoof-resistant IP extraction, RFC 7807 `429`, fail-open circuit breaker, and coarse Nginx outer shield |
| **Refresh Token Rotation + Reuse Detection** | Security | `RefreshTokenService` | Detects stolen refresh tokens via atomic rotation and revokes the whole family |
| **Optimistic Locking** | Concurrency | `Task.@Version`, `TaskConflictException`, `ObjectOptimisticLockingFailureException` | Prevents lost updates across concurrent writers (`409 Conflict`) |
| **Cursor (Keyset) Pagination** | Performance / API | `CursorCodec` | Stable, O(log n) pagination immune to concurrent inserts/deletes |
| **Bounded Worker Pool + Backpressure** | Reliability | `AsyncConfig` (`emailTaskExecutor`), `OutboxRelayService` | Caps memory/threads and returns rejected jobs to `PENDING` without burning retries |
| **Centralized Problem Details (RFC 7807)** | API Design | `ApiExceptionHandler`, `SecurityConfig` | Uniform `application/problem+json` error bodies across filters and controllers |

---

## Clean Architecture (Ports & Adapters) & SOLID

All cross-replica SSE code follows a strict **inward dependency rule**: high-level application logic depends only on small interfaces (*ports*), while Redis and Resilience4j details live strictly inside `infrastructure/redis/` (*adapters*).

```mermaid
flowchart TD
    Controller["NotificationController\n(Web Layer)"]
    Broker["NotificationSseBroker\n(Application Coordinator)"]
    Store["LocalSseEmitterStore\n(Local JVM Store)"]
    Metrics["SseMetrics\n(Metrics Facade)"]

    subgraph Ports["sse/port/ (Zero Redis or Resilience4j imports)"]
        PubPort["SseEventPublisher"]
        RegPort["SseConnectionRegistry"]
        DelPort["SseLocalDelivery"]
    end

    subgraph RedisAdapter["infrastructure/redis/ (All Redis SDK imports live here)"]
        RedisPub["RedisSseEventPublisher"]
        RedisReg["RedisSseConnectionRegistry"]
        RedisSub["RedisSseMessageListener"]
        RedisHealth["SseRedisHealthIndicator"]
        RedisCfg["SseRedisConfig"]
    end

    Controller --> Broker
    Broker --> Store
    Broker --> Metrics
    Broker --> PubPort
    Broker --> RegPort
    Store -.implements.-> DelPort
    RedisPub -.implements.-> PubPort
    RedisReg -.implements.-> RegPort
    RedisSub --> DelPort
    RedisCfg --> RedisSub
    RedisHealth --> Metrics
```

### How Each SOLID Principle Appears in This Codebase

- **S — Single Responsibility Principle (SRP)**
  - `NotificationSseBroker` (`src/main/java/com/example/demo/notifications/service/NotificationSseBroker.java`): coordinates `AFTER_COMMIT` triggers, scheduled heartbeats, fallback policy, and recovery reconciliation.
  - `LocalSseEmitterStore` (`src/main/java/com/example/demo/notifications/sse/LocalSseEmitterStore.java`): manages only local JVM `SseEmitter` maps, SSE framing, local cap fallback, and dead-emitter cleanup.
  - `SseMetrics` (`src/main/java/com/example/demo/notifications/sse/SseMetrics.java`): single owner for registering and incrementing SSE and cluster Micrometer meters.
  - `SseRedisProperties` (`src/main/java/com/example/demo/notifications/infrastructure/redis/SseRedisProperties.java`): immutable `@ConfigurationProperties("app.sse.redis")` record instead of scattered `@Value` strings.
  - `RedisSseEventPublisher`, `RedisSseConnectionRegistry`, and `RedisSseMessageListener` each handle one distinct Redis concern (outbound Pub/Sub, global Lua registry, inbound Pub/Sub).
- **O — Open/Closed Principle (OCP)**
  - Migrating from Redis Pub/Sub to AWS (ElastiCache / SNS / SQS) or plugging in test doubles requires adding new adapters implementing `SseEventPublisher` and `SseConnectionRegistry` — **zero changes** to `NotificationSseBroker` or `LocalSseEmitterStore`.
  - `ResilienceConfig` (`src/main/java/com/example/demo/config/ResilienceConfig.java`) exposes a shared `CircuitBreakerRegistry` so SMTP, S3/MinIO, or Kafka integrations can register named breakers without modifying existing circuit-breaking code.
- **L — Liskov Substitution Principle (LSP)**
  - Every `SseEventPublisher` and `SseConnectionRegistry` implementation adheres to the same failure contract: throw a `RuntimeException` on transport failure so `NotificationSseBroker` uniformly degrades to local delivery, sets `needsReconcile`, and records metrics.
  - Verified directly by substituting `FailingEventPublisher` and `ToggleableConnectionRegistry` in `NotificationSseBrokerFallbackTest`.
- **I — Interface Segregation Principle (ISP)**
  - Instead of one monolithic broker interface, SSE ports are split into three focused contracts (`SseEventPublisher`, `SseConnectionRegistry`, `SseLocalDelivery`).
  - `RedisSseMessageListener` depends only on the 3-method `SseLocalDelivery` port rather than the full `NotificationSseBroker`, preventing unnecessary coupling and circular dependencies.
- **D — Dependency Inversion Principle (DIP)**
  - Verified by automated boundary checks: **zero** `org.springframework.data.redis.*` imports outside `infrastructure/redis/` packages, **zero** `software.amazon.awssdk.*` imports outside `storage/infrastructure/s3/`, and **zero** `io.github.resilience4j.*` imports outside `config/ResilienceConfig.java` and `infrastructure/` packages.

---

## Gang of Four (GoF) Design Patterns

### 1. Adapter
- **Where:** `RedisSseEventPublisher`, `RedisSseConnectionRegistry`, `RedisSseMessageListener` (`src/main/java/com/example/demo/notifications/infrastructure/redis/`); `AppUserDetails` & `AppUserDetailsService` (`src/main/java/com/example/demo/auth/`).
- **How it works:** Translates `StringRedisTemplate`, `MessageListener`, and Jackson 3 serialization into the app's clean `SseEventPublisher` / `SseConnectionRegistry` / `SseLocalDelivery` ports. `AppUserDetails` adapts the domain `User` entity to Spring Security's `UserDetails`.
- **Interview pitch:** *"Adapters keep third-party SDK types out of core business logic, so swapping Redis for AWS or mocking Redis in unit tests doesn't ripple through services."*

### 2. Observer / Event-Driven (In-Process, Post-Commit & Pub/Sub)
- **Where:** `AuditEvent` (`src/main/java/com/example/demo/audit/AuditEvent.java`) observed by `AuditLogService`, `InAppNotificationEventListener`, and `NotificationEventListener`; `NotificationPushEvent` & `TaskCommentPushEvent` observed by `NotificationSseBroker`; Redis Pub/Sub channels observed by `RedisSseMessageListener`.
- **How it works:** Domain services publish immutable event records. Audit and inbox/outbox listeners run synchronously inside the transaction (`@EventListener`), while live SSE pushes run strictly at `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)`.
- **Interview pitch:** *"Splitting `@EventListener` (same transaction for DB consistency) from `AFTER_COMMIT` (external push after durability) prevents ghost notifications on rolled-back writes while keeping task/project services free of notification logic."*

### 3. Decorator
- **Where:** `AsyncConfig.mdcTaskDecorator()` (`src/main/java/com/example/demo/config/AsyncConfig.java`); Resilience4j `CircuitBreaker` wrapping calls in `RedisSseEventPublisher` and `RedisSseConnectionRegistry`.
- **How it works:** `mdcTaskDecorator()` wraps each `Runnable` with a closure that copies the caller thread's SLF4J MDC (`requestId`), executes the task, and restores the worker thread's previous MDC. Resilience4j wraps outbound Redis lambdas with failure tracking and short-circuiting.
- **Interview pitch:** *"Without a `TaskDecorator`, async email logs lose their `requestId` trace across thread boundaries; wrapping the runnable preserves observability without changing any task code."*

### 4. Chain of Responsibility
- **Where:** `RequestIdFilter` (`src/main/java/com/example/demo/RequestIdFilter.java`) → `SecurityFilterChain` (`src/main/java/com/example/demo/auth/config/SecurityConfig.java`) → `HandlerExceptionResolver` → `ApiExceptionHandler` (`src/main/java/com/example/demo/ApiExceptionHandler.java`); `DelegatingOAuth2TokenValidator` (`src/main/java/com/example/demo/auth/config/JwtConfig.java`).
- **How it works:** Each HTTP request flows sequentially through ordered filters (`Ordered.HIGHEST_PRECEDENCE` for correlation IDs, JWT auth, authorization), and security 401/403 exceptions are forwarded to `HandlerExceptionResolver` so `ApiExceptionHandler` emits the same RFC 7807 `ProblemDetail` body as controller exceptions.
- **Interview pitch:** *"Delegating filter-chain auth failures to `HandlerExceptionResolver` eliminates the classic Spring Security pitfall where filter 401s return a different JSON format than controller exceptions."*

### 5. Facade
- **Where:** `NotificationSseBroker` (`src/main/java/com/example/demo/notifications/service/NotificationSseBroker.java`); `AuthService` (`src/main/java/com/example/demo/auth/service/AuthService.java`).
- **How it works:** `NotificationController` calls one simple method (`sseBroker.subscribe(userId)`) while the facade coordinates local emitter registration, global Redis Lua cap enforcement, cross-replica eviction broadcasting, local fallback, and lease reconciliation. `AuthService` similarly coordinates `AuthenticationManager`, `JwtService`, `RefreshTokenService`, `PasswordEncoder`, and `MailVerificationService`.
- **Interview pitch:** *"Controllers stay thin and readable because complex multi-step workflows are hidden behind a single coordinator facade."*

### 6. Factory Method / Static Factory
- **Where:** DTO mappers `NotificationResponse.of(...)`, `TaskCommentResponse.of(...)`, `UserProfileResponse.of(...)`, `AuditLogResponse.of(...)`, `TaskResponse.of(...)`, `ProjectResponse.of(...)`; injectable `LongFunction<SseEmitter>` factory in `LocalSseEmitterStore`; `CircuitBreakerRegistry.circuitBreaker(...)`.
- **How it works:** Static `of(...)` factories centralize entity-to-DTO conversion (preventing JPA entities from leaking over HTTP). `LocalSseEmitterStore` accepts an optional `LongFunction<SseEmitter>` constructor argument so unit and integration tests inject `RecordingSseEmitter` cleanly without mocking frameworks or reflection.
- **Interview pitch:** *"Passing a lightweight factory function (`SseEmitter::new` in prod, a recording subclass in tests) keeps production code simple while making streaming behavior directly testable."*

### 7. Builder
- **Where:** Lombok `@Builder` entities (`User`, `AuditLog`, `OutboxEvent`, `RefreshToken`), `JwtClaimsSet.builder()`, `ResponseCookie.from(...)`, `SseEmitter.event()`, `CircuitBreakerConfig.custom()`, `Health.status(...)`.
- **How it works:** Constructs objects with many optional/named fields fluently and safely without telescoping constructors.

### 8. Strategy / Policy
- **Where:** `SseEventPublisher` / `SseConnectionRegistry`, `PasswordEncoder` (`BCryptPasswordEncoder(12)`), injectable `Clock` (`Clock.systemUTC()` in prod, fixed clock in tests — also injected into `JwtTimestampValidator` in `JwtConfig`), and tenant-isolation policies `ProjectSecurity` (`src/main/java/com/example/demo/project/ProjectSecurity.java`) & `TaskSecurity` (`src/main/java/com/example/demo/tasks/service/TaskSecurity.java`).
- **How it works:** Injecting `Clock` lets tests fast-forward token expiry, grace windows, and retention sweeps deterministically. `ProjectSecurity` and `TaskSecurity` enforce authorization via `@PreAuthorize` and intentionally return `404` instead of `403` for non-members to prevent cross-tenant existence enumeration.
- **Interview pitch:** *"Passing the same `Clock` bean to both `JwtService` and Spring's `JwtTimestampValidator` guarantees zero clock-skew bugs between token minting and verification in tests."*

### 9. Repository
- **Where:** `TaskRepository`, `ProjectRepository`, `NotificationRepository`, `OutboxEventRepository`, `AuditLogRepository`, `RefreshTokenRepository`, `UserRepository`, `EmailVerificationOtpRepository`, `TaskCommentRepository`.
- **How it works:** Separates data access logic (native/JPQL queries, keyset pagination, `FOR UPDATE SKIP LOCKED`) from services, using slim projections like `ProjectMemberSummary` and `ProjectTaskCounts` to avoid over-fetching entities.

### 10. Proxy (Spring AOP)
- **Where:** `@Transactional`, `@TransactionalEventListener`, `@PreAuthorize`, `@Scheduled` across services — explicitly demonstrated by `src/test/java/com/example/demo/auth/SelfInvocationTransactionDemoTest.java`.
- **How it works:** Spring wraps beans in dynamic proxies to start/commit transactions and enforce security annotations.
- **Interview pitch:** *"Self-invoking a `@Transactional` method inside the same class bypasses the Spring proxy — which is why we keep transaction boundaries on bean entry points and even have a test documenting that pitfall."*

---

## Distributed Systems, Security & Reliability Patterns

### 1. Transactional Outbox + `FOR UPDATE SKIP LOCKED` + Lease Recovery
- **Where:** `NotificationEventListener` (`src/main/java/com/example/demo/notifications/service/NotificationEventListener.java`), `OutboxRelayService` (`src/main/java/com/example/demo/outbox/OutboxRelayService.java`), `OutboxEventRepository`.
- **How it works:** Email jobs are inserted into PostgreSQL `outbox_events` inside the **same DB transaction** as the task/project write. `OutboxRelayService` claims due rows with `SELECT ... FOR UPDATE SKIP LOCKED`, sets `PROCESSING` with a 5-minute lease, **releases the DB connection before SMTP I/O**, retries with exponential backoff (`30s → 2m → 10m → 30m → 2h`), and recovers stuck leases via `recoverStuckProcessing()`.
- **Interview pitch:** *"Solves the dual-write problem without distributed 2PC, prevents two replicas from grabbing the same row, and never holds a HikariCP database connection open while waiting on slow SMTP sockets."*

### 2. Circuit Breaker + Graceful Local Degradation
- **Where:** `ResilienceConfig` (`src/main/java/com/example/demo/config/ResilienceConfig.java`), `SseRedisConfig`, `RedisSseEventPublisher`, `RedisSseConnectionRegistry`, `NotificationSseBroker`.
- **How it works:** The `sse-redis` Resilience4j circuit breaker monitors Redis failures in a sliding window (`minimumNumberOfCalls=3`, `slidingWindowSize=6`, `failureRateThreshold=50%`, `waitDurationInOpenState=15s`). Once `OPEN`, calls short-circuit in **0ms** (`CallNotPermittedException`) instead of blocking on the 3s socket timeout, and `NotificationSseBroker` immediately falls back to local RAM delivery and local 3-tab cap enforcement.

### 3. Epoch-Based State Reconciliation + Silent Client Resync
- **Where:** `RedisSseConnectionRegistry` (`managable:sse:epoch`), `NotificationSseBroker.reconcileWithRegistry(...)`, `LocalSseEmitterStore.sendResyncAll(...)`.
- **How it works:** Because heartbeats only call `EXPIRE` (never resurrecting normally evicted tabs), tabs opened during a Redis outage or after a silent Redis restart would otherwise vanish from global tracking. A cluster epoch key (`managable:sse:epoch`) detects silent restarts; on recovery from either an outage (`needsReconcile=true`) or epoch mismatch, each replica re-registers its live local tabs in FIFO order, evicts any global overflow, and sends `event: resync` (`{"reason": "redis_recovered"}`) so browsers silently reload missed notifications without dropping their SSE connection.

### 4. Atomic Scripted State Machine (Redis Lua)
- **Where:** `REGISTER_LUA` in `RedisSseConnectionRegistry` (`src/main/java/com/example/demo/notifications/infrastructure/redis/RedisSseConnectionRegistry.java`).
- **How it works:** Prunes expired lease members, sets the new 90s connection lease key, increments a monotonic per-user sequence counter (`INCR`, immune to clock skew and same-millisecond bursts), adds to a Sorted Set, and pops/deletes excess oldest connections atomically inside Redis's single-threaded Lua engine.

### 5. Distributed Leader Lock (PostgreSQL Advisory Lock)
- **Where:** `SweepingService.sweep()` (`src/main/java/com/example/demo/auth/service/SweepingService.java`).
- **How it works:** Acquires `pg_try_advisory_xact_lock(424242L)` so when multiple backend replicas fire the nightly 03:00 cron simultaneously, exactly one replica executes cleanup and releases the lock automatically when the transaction ends.

### 6. Non-Fatal Degraded Health Reporting
- **Where:** `SseRedisHealthIndicator` (`src/main/java/com/example/demo/notifications/infrastructure/redis/SseRedisHealthIndicator.java`), `application.properties`.
- **How it works:** Disables Spring Boot's fatal Redis health check and reports custom status `DEGRADED` mapped to **HTTP `200`** (while PostgreSQL `DOWN` still returns HTTP `503`). `management.endpoint.health.show-details=when_authorized` + `roles=ADMIN` keeps public `/actuator/health` minimal while exposing full `components.sseRedis` diagnostics to admins and `sse.redis.health` (`1=UP, 0=DEGRADED`) to Prometheus.

### 7. Refresh Token Family Rotation & Reuse Detection
- **Where:** `RefreshTokenService` (`src/main/java/com/example/demo/auth/service/RefreshTokenService.java`).
- **How it works:** Stores only SHA-256 hashes of opaque 256-bit refresh tokens grouped by a UUIDv7 `familyId`. Rotation uses an atomic conditional `UPDATE` (`markRotated`); if zero rows change, `diagnoseToken` distinguishes expiry, a benign concurrent tab race (30s grace window), and token theft (which revokes the entire token family).

### 8. Optimistic Locking
- **Where:** `Task.@Version` (`src/main/java/com/example/demo/tasks/entity/Task.java`), `TaskConflictException`, `ApiExceptionHandler`.
- **How it works:** Rejects stale edits with `409 Conflict` instead of silently overwriting another user's concurrent task changes.

### 9. Cursor (Keyset) Pagination
- **Where:** `CursorCodec` (`src/main/java/com/example/demo/common/CursorCodec.java`), used by `NotificationService`, `TaskCommentService`, and `AuditLogService`.
- **How it works:** Encodes `(createdAt, id)` as an opaque Base64URL cursor so pages never duplicate or skip rows when new records are inserted mid-scroll and stay fast at deep offsets (no `OFFSET N` scan).

### 10. Bounded Worker Pool & Backpressure
- **Where:** `AsyncConfig` (`emailTaskExecutor`: core 2, max 4, queue 100, 30s graceful shutdown) + `OutboxRelayService`.
- **How it works:** Prevents unbounded memory/thread growth under SMTP slowdowns. If the queue fills, `RejectedExecutionException` causes `OutboxRelayService` to log and reset the outbox row back to `PENDING` without burning a retry attempt.

### 11. Centralized RFC 7807 Error Handling
- **Where:** `ApiExceptionHandler` (`@RestControllerAdvice`, `Ordered.LOWEST_PRECEDENCE`) + `SecurityConfig`.
- **How it works:** Guarantees every API error (validation, auth, conflict, not-found, and unexpected 500s) returns standardized `application/problem+json` while still letting Spring's built-in `ProblemDetails` advice handle malformed JSON and `@Valid` failures first.

### 12. Non-Transactional External I/O + Compensating Cleanup
- **Where:** `AvatarService` (`src/main/java/com/example/demo/auth/service/AvatarService.java`), `AvatarStorage` (`src/main/java/com/example/demo/storage/port/AvatarStorage.java`).
- **How it works:** Performs S3 upload (`avatarStorage.store(...)`) **outside** any database transaction so HikariCP connections are never held waiting on object-storage network calls. It then swaps `users.avatar_url` inside a short `TransactionTemplate`. If the DB update throws, a compensating `deleteQuietly(stored.objectKey())` cleans up the newly uploaded object; if the DB update succeeds, the user's previous managed object is deleted best-effort.
- **Interview pitch:** *"Unlike `@Transactional` wrapping an S3 call (which exhausts the DB pool during slow uploads and can't roll back S3), explicit upload-then-swap with compensating delete keeps transactions tiny and prevents orphan files."*

### 13. Server-Side Media Sanitization & Immutable Content-Addressed URLs
- **Where:** `AvatarImageProcessor` (`src/main/java/com/example/demo/storage/AvatarImageProcessor.java`), `S3AvatarStorage` (`src/main/java/com/example/demo/storage/infrastructure/s3/S3AvatarStorage.java`).
- **How it works:** Rejects spoofed/corrupt files by decoding actual image bytes via `ImageIO`, enforces size/dimension bounds (2 MB, 10,000×10,000 max), center-crops onto a white 256×256 RGB canvas, and re-encodes as JPEG (stripping EXIF/GPS metadata). Each upload gets a unique UUID object key (`avatars/<userId>/<uuid>.jpg`) with `Cache-Control: public, max-age=31536000, immutable` — eliminating stale avatars while letting browsers cache for a full year.

### 14. Management Plane Isolation (Dedicated Management Port)
- **Where:** `src/main/resources/application.properties` (`management.server.port=8090`), `SecurityConfig.prometheusOnManagementPort` (`src/main/java/com/example/demo/auth/config/SecurityConfig.java`), `docker/Dockerfile`.
- **How it works:** Serves all Actuator endpoints on an internal-only port (`8090`) that is never exposed on the host in Compose and never proxied by Nginx. `prometheusOnManagementPort` permits unauthenticated `/actuator/prometheus` scraping **fail-closed** only when `management.server.port != server.port` and `request.getLocalPort() == mgmtPort`, while keeping `/actuator/metrics/**` restricted to `ROLE_ADMIN` and `/actuator/health` component details restricted to `ROLE_ADMIN`.
- **Interview pitch:** *"Separating the data plane (`8080`) from the management plane (`8090`) lets Prometheus scrape reliably without embedding long-lived admin JWTs while ensuring metrics never leak through the public API gateway."*

### 15. Provisioned Observability & Alert Inhibition
- **Where:** `monitoring/prometheus/` (`prometheus.yml`, `prometheus.scale.yml`, `prometheus.local.yml`, `alerts.yml`), `monitoring/alertmanager/alertmanager.yml`, `monitoring/grafana/`.
- **How it works:** Dashboards and datasources are stored as version-controlled code (Grafana provisioning), eliminating manual click-ops. Alertmanager groups alerts by `['alertname', 'job']` and uses **inhibition rules** so when `ManagableAppDown` (`critical`) fires, noisy downstream `warning` alerts for the same job are automatically suppressed.

### 16. Dual-Key Short-TTL JWT Revocation (`MGET`) & Fail-Open Circuit Breaker
- **Where:** `JwtService`, `JwtRevocationValidator` (`src/main/java/com/example/demo/auth/revocation/`), `RedisAccessTokenRevocationStore` & `AuthRevocationHealthIndicator` (`src/main/java/com/example/demo/auth/infrastructure/redis/`), `AuthService`, `RefreshTokenService`.
- **How it works:** Access JWTs carry both a unique `jti` (for single-device logout) and millisecond `iat_ms` (for same-second `logout-all` + re-login). Every authenticated request checks both keys in **one Redis `MGET` round-trip**, with TTLs bounded to the remaining token lifetime (+ 60s skew buffer). On Redis failure or open `auth-revocation` circuit breaker, validation **fails open** to signature/expiry checks, increments `auth.revocation.fail_open`, and reports `DEGRADED` HTTP `200` health.
- **Interview pitch:** *"Combining `jti` + millisecond `revoked-before` in a single `MGET` gives instant single-device logout, instant global logout/theft revocation, zero unbounded key growth, and availability-first fail-open resilience during Redis outages."*

### 17. Distributed Token Bucket (Atomic Redis Lua) & Defense-in-Depth Layered Rate Limiting
- **Where:** `RateLimiter` / `RateLimitPolicy` / `RateLimitDecision` (`src/main/java/com/example/demo/ratelimit/port/`), `RateLimitFilter`, `ClientIpResolver`, `RateLimitPolicyResolver`, `RateLimitMetrics`, `RedisRateLimiter` & `RateLimitHealthIndicator` (`src/main/java/com/example/demo/ratelimit/infrastructure/redis/`), `frontend/nginx.conf`, `frontend/nginx.scale.conf`.
- **How it works:** Every matching request executes an atomic Lua token-bucket script in Redis (`HMGET` → elapsed-time refill clamped with `math.max(0, now - last_ts)` → decrement or compute `retry_after_ms` → `HSET` + `PEXPIRE`) in **one round-trip**. `ClientIpResolver` validates IP literals (zero DNS lookups), ignores forwarded headers from non-private remote addresses, and walks `X-Forwarded-For` right-to-left to defeat client-spoofed leftmost entries. `RateLimitFilter` runs once inside `SecurityFilterChain` before JWT verification (and after `RequestIdFilter` / `CorsFilter`), returning RFC 7807 `429` + `X-RateLimit-*` / `Retry-After` headers. Redis outages or an open `rate-limiter` circuit breaker fail open while Nginx's coarse `limit_req` (~3× headroom) protects the backend from volumetric floods.
- **Interview pitch:** *"Layering a cheap coarse Nginx outer shield over an atomic Redis Lua token bucket gives exact shared quotas across replicas, zero race conditions, spoof-resistant IP extraction, standardized 429 headers, and fail-open availability if Redis goes down."*
