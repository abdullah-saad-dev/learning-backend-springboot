# Workspace Rules

## Git Commits
- Always split work into small, logical, atomic commits grouped by related changes. Never lump unrelated backend, frontend, infra, config, or docs changes into a single monolithic commit.
- Order commits by dependency so each commit is self-contained and builds cleanly on its own.
- Follow Conventional Commits (`feat(scope): ...`, `fix(scope): ...`, `perf(scope): ...`, `docs(scope): ...`, `chore(scope): ...`).
- When a shared file (such as `application.properties`) holds changes for multiple commits, stage only the lines/properties belonging to each commit.
- Never push to a remote unless explicitly asked.

## Planning & Design Decisions
- When planning architectural or design changes, do not assume or make design decisions unilaterally.
- Ask the user directly and explain what each option actually does in plain language without buzzwords.

## Clean Architecture & SOLID Principles
- Follow **Ports & Adapters (Clean Architecture)** for external integrations (Redis, Resilience4j, S3/MinIO, Kafka, SQS/SES, SMTP, etc.):
  - Domain and application services must **never** import external infrastructure SDKs directly.
  - Define small, technology-agnostic interfaces in a `port/` package and isolate all SDK/client/config code inside `infrastructure/<tech>/`.
- Apply **SOLID** principles to every new feature and refactor:
  - **SRP:** Give each class one clear responsibility (separate orchestration, in-memory state, metrics registration, typed config, and external adapters).
  - **OCP:** Design external integrations behind ports so swapping providers (e.g., Redis → AWS, MinIO → S3) adds a new adapter without editing core services.
  - **LSP:** Implementations of a port must honor the same failure/return contract so callers apply fallback and error-handling policies uniformly.
  - **ISP:** Keep ports narrow and role-specific (avoid monolithic interfaces that force unused dependencies or create circular references).
  - **DIP:** High-level services depend on abstractions (`port/*`), never concrete adapter classes.
- Practical conventions:
  - Inject `Clock` for time-sensitive logic so behavior is deterministic in tests.
  - Prefer immutable `@ConfigurationProperties` records over scattered `@Value` fields for grouped settings.
  - Treat optional/enhancing external services (like Redis for cross-replica SSE) as **non-fatal**: protect outbound calls with Resilience4j circuit breakers, fall back gracefully when possible, and report `DEGRADED` health (with `ROLE_ADMIN`-only details) rather than taking the whole app down.

## Design Patterns Documentation
- Maintain [docs/DESIGN_PATTERNS.md](docs/DESIGN_PATTERNS.md) as the interview-ready catalog of patterns used in this codebase.
- Whenever a change introduces or refactors a design pattern, Clean Architecture port/adapter, or distributed-systems/reliability mechanism, update `docs/DESIGN_PATTERNS.md` with the pattern name, exact class paths, problem solved, and concise interview explanation.
