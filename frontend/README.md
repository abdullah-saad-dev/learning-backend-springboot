# Managable — Frontend

React 18 + Vite single-page application for the multi-tenant Projects & Tasks platform. Connected to the live Spring Boot API (`USE_LIVE_API = true`).

## Running locally (development)

```bash
cd frontend
npm install
npm run dev        # http://localhost:5173
```

In development, [`vite.config.js`](vite.config.js) proxies `/api` and `/auth` to `http://localhost:8080`. Because the browser only talks to `localhost:5173`, requests stay same-origin and the `SameSite=Strict` `HttpOnly` refresh cookie is sent automatically on `/auth/refresh`.

## Running in Docker (production build)

From the repository root:

```bash
docker compose up --build
```

[`frontend/Dockerfile`](Dockerfile) performs a two-stage build:
1. **`node:22-alpine` (`build`)** — runs `npm ci && npm run build` to produce static assets in `/app/dist`.
2. **`nginx:1.27-alpine` (`runtime`)** — serves `/usr/share/nginx/html` with SPA history fallback and reverse-proxies `/api/` and `/auth/` to `http://app:8080` via [`nginx.conf`](nginx.conf).
   - Configures IP-based rate-limiting zones (`auth_limit`: `10r/m` + burst `5`, `api_limit`: `10r/s` + burst `20`).
   - Uses a dedicated `location = /api/notifications/stream` SSE proxy block with `proxy_buffering off`, `proxy_cache off`, 30m idle timeout (`1800s`), and a cap of `20` concurrent streams per client IP (HTTP `429` on overflow).

## Key Features

- **Silent Session Restoration & Auto-Refresh:** On boot, [`App.jsx`](src/App.jsx) calls `POST /auth/refresh` using the `HttpOnly` cookie to restore the session and populate `GET /auth/me`. Any `401` on an authenticated call transparently refreshes the access token once before retrying ([`src/api/client.js`](src/api/client.js)).
- **Real-Time SSE Inbox & Reconnect Handling:** [`InboxView.jsx`](src/components/inbox/InboxView.jsx) and [`App.jsx`](src/App.jsx) subscribe to `/api/notifications/stream` with `Last-Event-ID` reconnect replay, trigger a full inbox reload on `event: resync`, stop reconnecting on `event: replaced` (when a 4th tab evicts the oldest stream), and auto-refresh open task comments on reconnect.
- **Task Comments with `@mentions` & Cursor Pagination:** [`Inspector.jsx`](src/components/tasks/Inspector.jsx) supports creating, editing, deleting, and loading older comments via opaque cursor pagination (`cursor=` / `hasMore`), showing a `20+` badge when older pages exist.
- **Lazy Project Members & Paginated Project Search:** [`App.jsx`](src/App.jsx) caches project members lazily via `ensureProjectMembers(projectId)` instead of fanning out on login. [`ProjectsView.jsx`](src/components/projects/ProjectsView.jsx) and [`ProjectOverview.jsx`](src/components/projects/ProjectOverview.jsx) consume paginated `GET /api/projects` responses with `pg_trgm` partial name search, batch task counts for progress bars, and cursor-paginated activity logs (`"Load older activity"`).
- **View-Scoped Tasks & Server-Backed Palette Search:** Loads tasks per active view (page size 50 + `"Load more tasks"`), populates sidebar badge counts from `GET /api/tasks/summary`, and backs the `Ctrl+K` command palette ([`Palette.jsx`](src/components/overlays/Palette.jsx)) with debounced (`200ms`) server-side `q` search plus single-task fetch on notification click.
- **SMTP OTP Verification & Hardened Password Checklist:** [`AuthScreen.jsx`](src/components/auth/AuthScreen.jsx) validates password requirements (`8+ characters`, `1 number`, `1 special character`) with a live checklist before sending a 6-digit OTP email (`POST /auth/otp/send` & `POST /auth/otp/verify`).
- **Profile & Photo Management:** [`ProfileSheet.jsx`](src/components/overlays/ProfileSheet.jsx) lets users inspect account details and workspace stats, update their display name and bio, and upload/crop/remove a profile photo (`PUT /auth/me`).
- **Role-Driven Workspace:** Gold denotes projects you lead (`MANAGER`); blue denotes projects where you are a `MEMBER`. Solo projects (1 member) automatically lock task assignment to the creator.
- **Serialized Mutations & Optimistic Locking:** Consecutive status/priority/done toggles on the same task are queued per task so each request sends the latest `version`. A `409 Conflict` rolls back the optimistic state and renders a reconciliation strip in [`Inspector.jsx`](src/components/tasks/Inspector.jsx).
- **5-Second Deletion Grace Period with Undo:** Deleting a task or project optimistically removes it from the view and starts a 5-second countdown toast (`5s` $\rightarrow$ `1s`) with an **Undo** button and progress bar. The `DELETE` HTTP request is only sent after the 5-second grace window expires.

## Layout

```text
src/
  config.js              product name + USE_LIVE_API flag
  App.jsx                workspace state, SSE lifecycle, lazy members, view-scoped tasks, undo deletes
  api/
    client.js            fetch wrapper, Bearer token injection, 401 refresh retry, 409 conflict flag, SSE client
    index.js             auth, profile, project, member, cursor activity/comments/inbox, and task API functions
    fixtures.js          offline prototype fixtures (used only when USE_LIVE_API is false)
  lib/
    dates.js             due-date labels and overdue calculations
    roles.js             MANAGER → gold, MEMBER → blue, solo-project detection
    sound.js             optional UI notification sounds
    tasks.js             task grouping, filtering, and workflow helpers
  components/
    Icon.jsx  Stub.jsx
    auth/     AuthScreen
    inbox/    InboxView
    projects/ ProjectsView, ProjectOverview
    shell/    Rail, ProjectGroup, AccountMenu, TopBar
    tasks/    TaskList, TaskRow, Inspector
    overlays/ Palette, ConfirmSheet, NewTaskSheet, NewProjectSheet, EditProjectSheet, MembersSheet, ProfileSheet
    ui/       Popover, QuickMenu
  styles/                base, spine, auth, shell, overlays, responsive
```
