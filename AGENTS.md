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
