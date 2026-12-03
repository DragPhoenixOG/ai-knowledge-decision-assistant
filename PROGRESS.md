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
- [x] **Phase 1 — Backend foundation & schema**
  - Spring Boot 3.5.16 / Java 21 project in `backend/` (Web, Data JPA, Validation, Security,
    Actuator, PostgreSQL driver, Flyway, hibernate-vector) with Maven wrapper
  - `V1__baseline_schema.sql`: `CREATE EXTENSION IF NOT EXISTS vector` first, then
    `organizations`, `assistants`, `documents`, `chunks` (`vector(1024)` + generated `tsvector`),
    `usage_events`, `qa_log`; every org-scoped table carries `organization_id`, pinned by
    composite FKs
  - Entities + org-scoped repositories in `tenant/`, `knowledgebase/`, `pipeline/`
  - HikariCP tuned for Neon cold starts; `.env` at repo root imported automatically
  - Security: stateless, only `/actuator/health` public (JWT arrives in Phase 2)
  - Acceptance (verified in the dev container against a scratch Postgres 16 + pgvector, standing
    in for Neon; owner re-checks against Neon):
    - `./mvnw spring-boot:run` on an empty database, as a non-superuser owner role → Flyway
      applied V1, app started; `GET /actuator/health` → `200 {"status":"UP"}`;
      `GET /api/dashboard/me` → `403`
    - Database restarted under the running app (stand-in for a Neon suspend) → Hikari replaced
      the dead connections and the next request still returned UP
    - `./mvnw test` → 5/5 pass (`HealthEndpointIntegrationTest`, `SchemaIntegrationTest`:
      extension present, every entity round-trips incl. 1024-d vector and JSONB, generated
      `tsvector` populated, org-scoped document lookup, composite FK rejects a chunk filed under
      another org)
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
