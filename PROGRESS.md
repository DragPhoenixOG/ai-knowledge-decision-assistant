# Progress

Phases are worked strictly in order; each one is committed and pushed only after its
acceptance check passes. Notes under each phase record how acceptance was verified.

- [x] **Phase 0 — Scaffolding**
  - git repo, `.gitignore`, `README.md` stub, this file
  - `docker-compose.yml` with `postgres` (`pgvector/pgvector:pg16`, port 5432, named volume `pgdata`,
    healthcheck, credentials from `.env`)
  - `.env.example` with all required placeholders
  - Acceptance: `docker compose up -d postgres` → container reports `healthy`;
    `CREATE EXTENSION IF NOT EXISTS vector;` succeeds and `pg_extension` lists `vector`.
- [ ] Phase 1 — Backend foundation & schema
- [ ] Phase 2 — Organization auth & dashboard skeleton
- [ ] Phase 3 — Knowledge base upload & processing
- [ ] Phase 4 — Assistant URL & embed widget
- [ ] Phase 5 — Retrieval
- [ ] Phase 6 — LLM integration
- [ ] Phase 7 — System 1 decision models (Easy Rules)
- [ ] Phase 8 — End-to-end pipeline & `/api/ask`
- [ ] Phase 9 — Frontend
- [ ] Phase 10 — Error handling
- [ ] Phase 11 — Multi-tenant isolation tests
- [ ] Phase 12 — Test data
- [ ] Phase 13 — README.md
- [ ] Phase 14 — Demo video script
