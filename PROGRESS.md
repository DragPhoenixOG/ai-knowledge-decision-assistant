# Progress

Phases are worked strictly in order; each one is committed and pushed only after its
acceptance check passes. Notes under each phase record how acceptance was verified.

- [ ] **Phase 0 — Scaffolding** — files done; Neon check pending
  - git repo, `.gitignore` (Java, Node, IDE, `.env`), `README.md` stub, this file
  - `.env.example` with every variable documented: `DATABASE_URL`, `DATABASE_USER`,
    `DATABASE_PASSWORD`, `AWS_REGION`, `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`,
    `BEDROCK_EMBEDDING_MODEL_ID`, `BEDROCK_LLM_MODEL_ID`, `JWT_SECRET`, `APP_BASE_URL`
  - No Docker / docker-compose (the earlier Docker scaffolding was removed when the spec moved
    to Neon)
  - Acceptance:
    - [x] `.env.example` complete and documented
    - [x] `.env` gitignored (verified with `git check-ignore .env`)
    - [ ] `CREATE EXTENSION IF NOT EXISTS vector;` succeeds against the Neon database
      (run by the owner, who holds the connection string)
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
