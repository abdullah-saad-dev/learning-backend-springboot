# Local Ports, Backend Endpoints & Inspection URLs

Quick-reference cheat sheet for every port, endpoint, dashboard, and CLI command used when running **Managable** locally or via Docker Compose.

---

## Master Ports Table

### Backend (Spring Boot)

| Host Port | Container Port | Service | Access / Scope | Notes |
|---|---|---|---|---|
| `8080` | `8080` | Main API (`app` / Replica 1) | Public app plane | REST API, Auth, SSE, Swagger UI (`/docs`) |
| `8081` | `8080` | Replica 2 API (`app-2`) | Only in `docker-compose.scale.yml` | Load-balanced behind Nginx (`:5173`) |
| `8090` | `8090` | Actuator Management Plane | Internal-only (never proxied by Nginx or published by Compose) | Directly reachable on `localhost:8090` when running from IntelliJ / `mvnw` |

### Frontend

| Host Port | Container Port | Service | Access / Scope | Notes |
|---|---|---|---|---|
| `5173` | `80` (Nginx) / `5173` (Vite) | Web UI & Reverse Proxy | Browser entry point | Proxies `/api`, `/auth`, and `/avatars` |

### Data & Storage

| Host Port | Container Port | Service | Default Local Dev Login | Notes |
|---|---|---|---|---|
| `5432` | `5432` | Standalone local PostgreSQL (`pg-db`) | `task_api` / `task_api` (or `secrets.env`) | Used when running Spring Boot from IntelliJ / `mvnw` |
| `5433` | `5432` | Compose PostgreSQL (`postgres`) | `task_api` / `task_api` | Mapped to `5433` to avoid colliding with local `5432` |
| `6379` | `6379` | Redis (`redis:7-alpine`) | None (local dev) | SSE Pub/Sub, global 3-tab cap, JWT revocation, rate limiting |
| `9000` | `9000` | MinIO S3 API (`minio`) | `minioadmin` / `minioadmin` | S3-compatible endpoint used by AWS SDK v2 |
| `9001` | `9001` | MinIO Web Console (`minio`) | `minioadmin` / `minioadmin` | Browser UI for inspecting uploaded avatars |

### Monitoring & Alerting

| Host Port | Container Port | Service | Default Local Dev Login | Notes |
|---|---|---|---|---|
| `3000` | `3000` | Grafana OSS (`grafana`) | `admin` / `admin` | Provisioned dashboard: **Managable — Production Overview** |
| `9090` | `9090` | Prometheus (`prometheus`) | None | Scrapes port `8090` every 10s, evaluates 13 alert rules |
| `9093` | `9093` | Alertmanager (`alertmanager`) | None | Groups, inhibits, and routes firing alerts |

---

## Backend Ports Breakdown (`8080`, `8081`, `8090`)

### App Port (`http://localhost:8080` — and `:8081` in scale mode)

- **API Docs (Swagger UI):** `http://localhost:8080/docs`
- **OpenAPI JSON:** `http://localhost:8080/v3/api-docs`
- **Auth Endpoints:**
  - `POST /auth/signup`, `POST /auth/login`, `POST /auth/refresh`
  - `POST /auth/logout` (idempotent `204`, revokes single-device `jti`), `POST /auth/logout-all` (revokes all user access tokens)
  - `POST /auth/otp/send`, `POST /auth/otp/verify`
  - `GET /auth/me`, `PUT /auth/me` (`username` + `bio` only)
  - `POST /auth/me/avatar` (multipart upload), `DELETE /auth/me/avatar`
- **Application Endpoints:**
  - `/api/projects/**`
  - `/api/tasks/**` (including comments & summary)
  - `/api/notifications/**`
  - `GET /api/notifications/stream` (Server-Sent Events; supports `Last-Event-ID` replay)

> **Security note:** `/actuator/prometheus` is intentionally **blocked** on port `8080` (`401` anonymous, `404` even for `ROLE_ADMIN`) and is only served on the dedicated management port `8090`.

### Management Port (`http://localhost:8090`)

| Endpoint | Auth Required | What It Shows |
|---|---|---|
| `GET http://localhost:8090/actuator/health` | Public (minimal) / `ROLE_ADMIN` (full details) | Public returns `{"status":"UP"\|"DEGRADED"}` (HTTP `200`). With `Authorization: Bearer <ADMIN_JWT>`, shows `components.db`, `sseRedis`, `avatarStorage`, `authRevocation`, and `rateLimiter` |
| `GET http://localhost:8090/actuator/info` | Public | App name, version, description |
| `GET http://localhost:8090/actuator/prometheus` | Unauthenticated on `:8090` only | Raw Prometheus/OpenMetrics scrape payload |
| `GET http://localhost:8090/actuator/metrics` | `ROLE_ADMIN` JWT | List of all Micrometer metric names |
| `GET http://localhost:8090/actuator/metrics/<name>` | `ROLE_ADMIN` JWT | Single metric details (e.g. `sse.emitters.active`, `ratelimit.requests`) |

---

## Browser & CLI Inspection Cheat Sheet

### Browser URLs

- **Web App:** `http://localhost:5173`
- **Swagger UI:** `http://localhost:8080/docs`
- **Grafana OSS:** `http://localhost:3000` (`admin` / `admin`) → **Dashboards → Managable → Managable — Production Overview**
- **Prometheus:**
  - Targets (check `managable-app` is `UP`): `http://localhost:9090/targets`
  - Alerts (`firing` / `pending` / `inactive`): `http://localhost:9090/alerts`
  - Alert Rules (13 loaded): `http://localhost:9090/rules`
  - Ad-hoc PromQL Graph: `http://localhost:9090/graph`
- **Alertmanager:**
  - Web UI: `http://localhost:9093`
  - Active alerts JSON: `http://localhost:9093/api/v2/alerts`
- **MinIO:**
  - Web Console: `http://localhost:9001` (`minioadmin` / `minioadmin`) → **Buckets → `managable-avatars`**
  - API Liveness Check: `http://localhost:9000/minio/health/live`

### Redis Inspection (`:6379`)

Open `redis-cli` inside the Docker container:

```powershell
docker exec -it demo1-redis-1 redis-cli
```

Useful commands inside `redis-cli`:

```text
# Live-stream SSE Pub/Sub traffic (notifications, comments, cross-replica evictions)
SUBSCRIBE managable:sse:notifications managable:sse:comments managable:sse:evictions

# Inspect SSE cluster epoch & per-user connection cap leases
KEYS "managable:sse:*"

# Inspect active JWT revocations (per-device jti and per-user revoked-before ms)
KEYS "managable:auth:revoked:*"

# Inspect distributed rate-limit token buckets and remaining TTL (ms)
KEYS "managable:ratelimit:*"
HGETALL managable:ratelimit:auth:127.0.0.1
PTTL managable:ratelimit:auth:127.0.0.1
```

### Quick PowerShell Health & Metrics Checks

```powershell
# Minimal health check (UP or DEGRADED -> HTTP 200; DB DOWN -> HTTP 503)
Invoke-RestMethod http://localhost:8090/actuator/health

# Full component breakdown (requires ROLE_ADMIN JWT)
Invoke-RestMethod http://localhost:8090/actuator/health -Headers @{ Authorization = "Bearer <ADMIN_JWT>" }

# Check live Prometheus target status & active Alertmanager alerts
(Invoke-RestMethod http://localhost:9090/api/v1/targets).data.activeTargets | Select-Object scrapeUrl, health
Invoke-RestMethod http://localhost:9093/api/v2/alerts
```

### PostgreSQL Connection Info

- **Standalone local DB (IntelliJ / `mvnw`):** `jdbc:postgresql://localhost:5432/task_api` (user/pass from `secrets.env`)
- **Docker Compose DB:** `jdbc:postgresql://localhost:5433/task_api` (default `task_api` / `task_api`)

---

## Common Docker Compose Run Modes

### 1. Local Dev (IntelliJ / `mvnw` on host + Docker infra & monitoring)

Starts Redis, MinIO, Prometheus (scraping `host.docker.internal:8090`), Alertmanager, and Grafana:

```powershell
docker compose -f docker-compose.yml -f docker-compose.monitoring-local.yml up -d redis minio prometheus alertmanager grafana
```

### 2. Full Stack in Docker Compose (single backend replica)

```powershell
docker compose up --build
```

### 3. Multi-Replica Scale Demo (2 backend replicas behind Nginx)

Replica 1 on `:8080`, Replica 2 on `:8081`, load-balanced UI/API on `:5173`:

```powershell
docker compose -f docker-compose.yml -f docker-compose.scale.yml up --build
```
