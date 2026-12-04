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
- [x] **Phase 2 — Organization auth & dashboard skeleton**
  - `POST /api/auth/register` (bcrypt password, default assistant with a 256-bit random
    `ast_…` token, returns JWT), `POST /api/auth/login` (HS256 JWT: `sub` = org id, `email`,
    24 h expiry)
  - Security chain: `/api/auth/**`, `/api/ask`, `/api/public/**`, health public;
    `/api/dashboard/**` needs a JWT; everything else denied. Org id reaches controllers only as
    `OrgPrincipal` from the JWT
  - `GET /api/dashboard/me`; shared `{"error","message"}` JSON errors (incl. 401/403 from
    Spring Security); CORS (widget routes: any origin, dashboard: `APP_BASE_URL` only)
  - Acceptance (scratch Postgres in the dev container):
    - `AuthAndTenantIsolationIntegrationTest` (5 tests) passes: two orgs register + log in and
      each JWT's `/me` returns only its own org, even with the other org's id in the query
      string; missing, malformed, wrongly-signed, expired and assistant tokens all get 401;
      unknown email and wrong password give identical 401s; duplicate email (any case) → 409;
      invalid input → 400
    - Running app checked with curl: same register/login/`/me` isolation, JWT payload has
      `sub`/`email`/24 h expiry, CORS preflight allowed for `APP_BASE_URL` and refused (403)
      for other origins on dashboard routes, allowed for any origin on `/api/ask`
    - App refuses to start without a 32+ byte `JWT_SECRET`
    - Full suite: 10/10 pass
- [x] **Phase 3 — Knowledge base upload & processing**
  - `POST/GET/DELETE /api/dashboard/documents`: validation (10 docs, 10 MB, PDF header,
    readable PDF, 20 pages) with named error codes; doc limit enforced under an org row lock
  - Processing: PDFBox per-page text → page-bounded sentence chunker (~400 tokens, 300–500,
    ~15% overlap, paragraph-aware) → Titan v2 embeddings via `BedrockEmbeddingClient` (AWS SDK
    v2, 4 concurrent calls) → chunks saved, document `READY`; any failure → `FAILED` + reason;
    sweeper fails documents stuck in `PROCESSING` > 15 min
  - Local per-org file storage behind a `DocumentStorage` interface
  - Acceptance (scratch Postgres; **embeddings from the offline test fake, per option B** —
    owner verifies real Titan locally):
    - `DocumentUploadIntegrationTest` (5) and `TextChunkerTest` (3) pass; full suite 18/18
    - Running app (`spring-boot:test-run`) with curl and a reportlab-made 3-page PDF: `201 READY`,
      4 chunks on pages 1/1/2/3 with sentence overlap; 21-page PDF → `400 PAGE_LIMIT_EXCEEDED`
      ("PDF has 21 pages; maximum is 20."); non-PDF → `415 INVALID_FILE_TYPE`; 11th document →
      `409 DOCUMENT_LIMIT_EXCEEDED`; org B deleting org A's document → `404`; org A delete →
      `204`, document row, chunks and file gone
    - Embedding outage and text-less PDF → `FAILED` with a stored reason, shown in the list
- [x] **Phase 4 — Assistant URL & embed widget**
  - `GET /api/dashboard/assistant` (token, public URL, `<script>` and `<iframe>` embed code),
    `POST /api/dashboard/assistant/regenerate` (rotates in place)
  - `POST /api/ask`: token resolved against `assistants` on every call (generic 401), empty /
    over-long question → 400; returns a fixed connection message until Phase 8 adds the pipeline
  - `GET /api/public/assistants/{token}` (org display name); backend serves `/widget.js`
  - `embed-widget/widget.js` (vanilla JS, Shadow DOM, source chips, muted "not in knowledge
    base" style, error states, keyboard + mobile friendly), `demo-external-page.html`
    (fictional Acme University site), `embed-widget/README.md`
  - Acceptance (scratch Postgres in the dev container):
    - `AssistantIntegrationTest` (4) passes: embed code/URL shape, regenerate → old token 401 on
      `/api/ask` and `/api/public/**` (identical to a never-issued token), new token works, other
      org untouched; ask validation; `/widget.js` served publicly. Full suite 22/22
    - Browser check (headless Chromium): the `embed.script` snippet from the running backend
      pasted into a copy of `demo-external-page.html`, opened as a `file://` page → widget shows
      "Ask Acme University", a question gets the backend's reply; after regenerating, the same
      page shows the invalid-link message and disables input; source chips and the
      not-in-knowledge-base style render correctly (stubbed responses); panel fits a 390 px phone
    - Dashboard UI for the snippet and the `/assistant/{token}` iframe page come with the React
      app in Phase 9
- [x] **Phase 5 — Retrieval**
  - `RetrievalService`: hybrid search in one SQL statement: pgvector cosine similarity
    (0.7) + Postgres full-text `ts_rank_cd` over OR-ed `plainto_tsquery` terms (0.3); top-k 5;
    below min score 0.20 → flagged not relevant. Org filter on both `chunks` and `documents`
    inside the query; READY documents only; exact scan (no ANN index needed at this size)
  - `POST /api/dashboard/retrieval/preview` shows candidates and scores for threshold
    calibration; `RETRIEVAL_TOP_K` / `RETRIEVAL_MIN_SCORE` overrides
  - Embedding failures → 503 `AI_SERVICE_UNAVAILABLE`
  - Acceptance (scratch Postgres; offline fake embedder per option B):
    - `RetrievalIsolationIntegrationTest` (3) passes: search via org A's assistant token returns
      only org A's chunks even when org B holds a closer match (and vice versa, also through the
      preview endpoint with org B's JWT); off-topic and other-org questions → not relevant,
      no chunks; top-k = 5, best first, keyword score only on term-matching chunks. Full suite
      25/25
    - Running app: two orgs with real PDFs; preview for org A's own topic → relevant (0.43, the
      right page first); org B's topic and an off-topic question against org A → not relevant
      (≤ 0.13); org B never sees org A's document
    - Owner to calibrate the threshold against real Titan with the preview endpoint
- [x] **Phase 6 — LLM integration**
  - `llm/`: `LlmClient` (`understand`, `generateAnswer`), `BedrockLlmClient` (AWS SDK v2
    `InvokeModel`, Messages body, `anthropic_version: bedrock-2023-05-31`, reads only `text`
    blocks, handles `refusal` / `max_tokens`), `DecompositionParser` (defensive, falls back to
    direct-info), `DecompositionSchema` (structured outputs), `PromptTemplates` loading
    `resources/prompts/*.txt`
  - Decomposition JSON: `question_type` (6 types), `intent`, stated `facts`, requested
    `decisions` from `DecisionCatalog` (`merit_eligibility`, `policy_category`,
    `scholarship_strength`, implemented in Phase 7)
  - `/api/ask` now runs token → retrieval → LLM #1 → LLM #2 → references from the citations
    in the answer; no relevant chunks → "not in the knowledge base" with no LLM call
  - Bedrock retry: one retry with backoff; failures → `503 LLM_UNAVAILABLE` (generic message)
  - `BEDROCK_LLM_MODEL_ID` example is now `global.anthropic.claude-haiku-5-5` (Claude 3.5 Haiku
    is retired; current models need an inference-profile ID)
  - Acceptance (scratch Postgres; **LLM and embeddings from offline fakes per option B**; owner
    verifies against real Bedrock):
    - `AskPipelineIntegrationTest` (3): "What is the attendance policy?" against a real uploaded
      2-page PDF → `ANSWERED`, reference `Attendance_Policy.pdf` page 2 (the page that holds the
      answer), `decisionsUsed` empty, decomposition requested no decisions; a question only
      another org's PDF answers → `NOT_IN_KNOWLEDGE_BASE` with zero LLM calls; model's
      `NOT_IN_KNOWLEDGE_BASE` reply and an LLM outage → clean 200 / `503 LLM_UNAVAILABLE`
    - `BedrockLlmClientTest` (3, mocked Bedrock client): exact InvokeModel body (version,
      max_tokens, system, user message with `<documents>`/`<question>`, JSON schema, no `model`
      field), thinking blocks skipped, marker / refusal / throttling / truncation / missing model
      ID handling; `DecompositionParserTest` (3); `CitationsTest` (2). Full suite 36/36
- [x] **Phase 7 — System 1 decision models (Easy Rules)**
  - `org.jeasy:easy-rules-core` 4.1.0; `decision/` package: `DecisionFacts` (LLM JSON facts →
    typed, validated Easy Rules `Facts`), `DecisionRule` + three implementations, each a
    prioritised set of Easy Rules `Rule`s fired with skip-on-first-applied:
    - BOOLEAN `MeritScholarshipEligibilityRule`: `year >= 2 && gpa >= 7.5 && !conflicting`
    - CHOICE `PolicyCategoryRule`: DISCIPLINARY > FINANCIAL > ACADEMIC > GENERAL by topic keywords
    - SCORE `ScholarshipStrengthScoreRule`: GPA 50% / year 20% / extracurricular 30% (constants)
  - `DecisionOrchestrator`: one `CompletableFuture` per requested decision on a dedicated pool,
    per-decision `Facts`, 2 s timeout, failures isolated as `ERROR` results; startup check that
    the rule beans match `DecisionCatalog`
  - Acceptance (plain unit tests, no Spring, no LLM, no network):
    - `DecisionOrchestratorTest` (3): scholarship example (year 3, GPA 8.2, sports scholarship)
      → BOOLEAN `false`, CHOICE `FINANCIAL`, SCORE `66`, measured under 50 ms (≈0.6 ms warm);
      three 300 ms rules finish in ≈316 ms on 3 threads (sequential would be ≥ 900 ms); a rule
      whose condition throws → `ERROR` for that decision only, catch-all rule didn't answer in
      its place; no decisions requested → nothing runs
    - Rule tests against facts: `MeritScholarshipEligibilityRuleTest` (3: exact thresholds,
      sports-scholarship conflict, missing / 4-point-scale GPA), `PolicyCategoryRuleTest` (2),
      `ScholarshipStrengthScoreRuleTest` (2). Full suite 46/46
- [x] **Phase 8 — End-to-end pipeline & `/api/ask`**
  - `AskPipelineService.process`: token → org (401) → question check (400) → tenant-scoped
    retrieval → LLM #1 understand → `DecisionOrchestrator.run` (System 1, skipped when no
    decisions named) → LLM #2 grounded answer → cited references → audit → `{answer, outcome,
    references, decisionsUsed}`. Not one transaction: no DB connection held across Bedrock calls
  - `AskAuditService`: `QUESTION_ASKED` per valid question, then one `qa_log` row +
    `ANSWERED`/`UNABLE_TO_ANSWER` in a short transaction; `decomposition_json` (LLM output) and
    `decisions_json` (rule-engine output) stored separately, NULL = stage never ran, `[]` = ran
    with nothing to do. Stage failures are still logged (answer NULL, `UNABLE_TO_ANSWER`) and
    rethrown to `GlobalExceptionHandler`; audit write failures are logged, never shown to visitors
  - Acceptance (scratch Postgres in the dev container, offline Titan/Claude fakes, real rules):
    - `AskPipelineIntegrationTest` (5): the scholarship multi-condition question ("3rd year, GPA
      8.2, already have a sports scholarship — eligible for the merit scholarship, and what are
      my chances?") against an uploaded `Scholarship_Rules.pdf` → `ANSWERED`, reference page 2,
      `decisionsUsed` = `merit_eligibility=false` (rule `merit_eligibility.not_eligible`),
      `policy_category=FINANCIAL`, `scholarship_strength=66`; its `qa_log` row has
      `decomposition_json` = `multi_condition_decision` + facts (year 3, gpa 8.2,
      has_sports_scholarship) + requested decision names, and `decisions_json` = the three rule
      results with fired rule names and facts used, neither containing the other's content;
      usage 1 asked / 1 answered. Direct-info question logs `decisions_json = []`; not-found logs
      NULL decomposition/decisions + `UNABLE_TO_ANSWER`; LLM outage → 503 and a row with NULL
      answer; empty question / bad token → no usage events. Full suite 48/48
    - Manual run (`spring-boot:test-run`, real HTTP): sample `Scholarship_Rules.pdf` uploaded →
      the same question returns the three decisions; `psql` on `qa_log` shows the two JSON
      columns side by side; usage 2 asked / 1 answered / 1 unable after an off-topic question
    - To verify on your side with real Bedrock: ask the same question through the widget, then
      run the `qa_log` query in the README to see Claude's decomposition next to the rule
      results
- [x] **Phase 9 — Frontend**
  - `frontend/`: React 19 + TypeScript + Vite 7 + Tailwind CSS 4 + React Router 7; no component
    library. Pages: login, register, Knowledge Base, Assistant, Usage, public
    `/assistant/{token}` chat page; responsive (sidebar → drawer on mobile)
  - Knowledge Base: drag-drop / file picker, multi-file queue uploaded one at a time with upload
    progress then a processing state, client-side checks (PDF type, size, remaining slots) before
    the server's, list with status / pages / size / uploaded time / failure reason, delete via a
    confirmation dialog, "N/10 documents" indicator, polling while a document is PROCESSING
  - Assistant: public URL with copy + open, `<script>` / `<iframe>` snippets with copy,
    regenerate behind a confirmation dialog, warning when no document is ready
  - Usage: totals and answer rate, 14-day stacked bar chart (validated colour pair, hover
    tooltips, table view), latest 20 questions with outcome, sources and answer
  - Public page: chat with source chips, muted "not in the documents" style (not an error),
    retryable error bubble, collapsible "How this was decided" rule results, Enter to send,
    1,000-character counter, invalid/rotated link screen; works inside the `<iframe>` snippet
  - Backend for the Usage page: `GET /api/dashboard/usage` (`UsageService`, JWT-scoped) and
    migration `V2__qa_log_outcome.sql` (`qa_log.outcome`: ANSWERED / NOT_IN_KNOWLEDGE_BASE /
    FAILED, existing rows backfilled)
  - Acceptance (backend on scratch Postgres with the offline AI fakes, `npm run dev`, headless
    Chromium via Playwright):
    - Full click-through passed: register → upload 2 PDFs (plus a 21-page one, rejected with
      "PDF has 21 pages; maximum is 20.") → both READY, "2/10 documents" → copy the assistant URL
      (clipboard checked) → open it in a fresh browser context (incognito) → ask the scholarship
      question → answer with a "Scholarship_Rules.pdf — Page 1" source chip and the three rule
      results; an off-topic question shows the muted "Not in the documents" reply
    - Also checked: Usage chart, tooltip and table; regenerate dialog, then the old link shows
      "This assistant link isn't valid"; delete dialog (2/10 → 1/10); `<iframe>` snippet pasted
      into a `file://` page works; iPhone 13 viewport has no horizontal scroll; wrong password
      message; logout and the protected-route redirect. No page errors
    - `npm run build` (strict TypeScript) passes; backend `AskPipelineIntegrationTest` (6) adds
      usage-endpoint isolation between two organizations
- [x] **Phase 10 — Error handling**
  - Most handling already existed from earlier phases (one `@RestControllerAdvice`, the
    `{"error","message"}` shape, upload validation, `FAILED` documents with reasons, per-rule
    error results). This phase closed the gaps and proved each case:
    - Bedrock timeouts are configurable (`BEDROCK_ATTEMPT_TIMEOUT` 60 s, `BEDROCK_CALL_TIMEOUT`
      130 s, retry included); the client setup is one `BedrockConfig.configure(...)` shared by
      production and tests
    - A Titan failure while embedding the visitor's question is now `503 LLM_UNAVAILABLE` (was
      `AI_SERVICE_UNAVAILABLE`): one code for "the assistant is unavailable"
    - Database unreachable (`CannotCreateTransactionException`, `DataAccessResourceFailureException`)
      → `503 SERVICE_UNAVAILABLE` instead of a generic 500
    - `docs/error-handling.md`: every code, how to trigger it, which test covers it
    - `scripts/error-checklist.sh`: the checklist against a live backend (bash + curl; builds its
      own test PDFs), plus `--bedrock-down` for the Bedrock failure cases
  - Acceptance:
    - `ErrorHandlingChecklistIntegrationTest` (9): each spec item in order, asserting status,
      code and a body of exactly `error` + `message`; "no relevant knowledge" is a 200 with no
      `error` field; a `policy_category` rule broken inside the running app (Mockito spy) gives
      that decision `ERROR` while the other two are decided and the answer is still written; a
      document left `PROCESSING` is failed by the sweeper with a reason
    - `BedrockFaultsIntegrationTest` (9): the real AWS SDK client with production retry/timeout
      settings against a local Bedrock stub. Throttled once → answered (3 Claude requests);
      throttled or 5xx twice → 503 after exactly 2 attempts, audited as `FAILED`; 403
      `AccessDeniedException` → 1 attempt, 503, no ARN / account ID / request ID / model ID in
      the body; attempt slower than the 1 s test timeout → abandoned and retried; never answering
      → 503 within the call budget; Titan failing on the question → 503 with no Claude call;
      Titan failing during upload → `FAILED` with the embedding reason
    - `GlobalExceptionHandlerTest` (6): exceptions carrying ARNs, request IDs, a Neon host, a
      Hikari pool message and SQL come out as generic 503/500/413 bodies with none of it
    - `scripts/error-checklist.sh` against `spring-boot:test-run` over real HTTP (Tomcat):
      26/26 passed, including 11 MB and 26 MB uploads → 413 `FILE_TOO_LARGE`. `--bedrock-down`
      against `spring-boot:run` with dummy AWS keys and invalid model IDs: 2/2 passed; real AWS
      answered 403 (invalid security token), which was not retried, logged in full, and returned
      as a generic `LLM_UNAVAILABLE` / document `FAILED`
    - Full backend suite: 73 tests, all passing
    - To verify on your side: `scripts/error-checklist.sh` against your Neon + Bedrock backend,
      then once more with `--bedrock-down` after restarting with invalid model IDs
- [x] **Phase 11 — Multi-tenant isolation tests**
  - `MultiTenantIsolationIntegrationTest` (6 tests): Acme University (attendance, scholarship
    PDFs) vs Globex Corporation (leave, remote-work PDFs), through the real HTTP API. Every
    "blocked" check has a control showing that the same request works for the owner:
    - Org A's assistant asked a question only org B's PDF answers → `NOT_IN_KNOWLEDGE_BASE`, no
      org B text in the response, org A's `qa_log` or the LLM's context (`FakeLlmClient` now
      records every excerpt it is given). Same with org B's sentence pasted verbatim, and in
      reverse. A half-A/half-B question is answered from org A's documents only
    - Org A's assistant token → 401 on every `/api/dashboard/**` endpoint, enumerated from
      Spring's handler mappings at runtime (9 today) as `Bearer`, `?access_token=` and raw
      header; nothing changed as a side effect; org A's JWT gets 2xx on all 9
    - Org A's JWT on org B's document → 404, byte-for-byte the same as a nonexistent ID, for
      both GET and DELETE; org B's row, chunks and file untouched
    - Account, assistant, usage and retrieval preview are scoped; rotating A's token leaves B's
    - A JWT with `sub` edited to org B, or with `"alg": "none"`, → 401
  - New `GET /api/dashboard/documents/{id}` (org-scoped) so "fetch another organization's
    document" is a literal check
  - Mutation check: removing the organization filter from the retrieval SQL fails 3 tests;
    looking documents up by ID alone fails the fetch/delete test (code restored afterwards)
  - `docs/isolation-tests.md`: quotable summary, what was tested, results, mutation checks, how
    isolation is enforced, related tests. README has a new "Security and tenant isolation"
    section naming all six tests
  - Full backend suite: 79 tests, all passing
- [x] **Phase 12 — Test data**
  - `test-data/org-a/` (Acme University) has 3 PDFs (10 pages, 21 KB):
    - Scholarship_Rules (5 pages: Merit, Sports, Community Leadership, the strength score table, how to apply);
    - Attendance_Policy (3 pages);
    - Academic_Calendar (2 pages).
  - `test-data/org-b/` (Globex Corporation) has 3 PDFs (8 pages, 16 KB): Leave_Policy (3), Remote_Work_Policy (2) and Expense_Policy (3).
  - Each folder has a README describing every page and the deliberate overlaps (the same "leave of absence" words in both organizations, with different facts).
  - The PDFs are generated from Markdown in `test-data/source/` by `test-data/generate_pdfs.py` (ReportLab):
    - explicit page breaks, so page references stay stable (the script fails if a page overflows);
    - running headers and "Page N of M" footers, like real documents;
    - byte-for-byte reproducible output.
  - `test-data/test-questions.md` and `.json` hold 19 questions:
    - Acme: A1–A12; Globex: B1–B7.
    - Every category is covered: direct (4), policy (3), procedural (3), multi-condition (4), several decisions (A7: BOOLEAN + CHOICE + SCORE = 80), comparison (1), not in the knowledge base (3, two of them another organization's topic).
    - Each question lists the expected outcome, pages, decision values and what a good answer says.
  - `scripts/demo-data.mjs` (Node 20+, no dependencies):
    - `setup` registers or logs in both organizations and uploads their PDFs. It is idempotent: READY files are skipped, FAILED ones replaced. It prints the logins and assistant URLs.
    - `ask [IDs]` asks the questions and flags `DIFFERS` / `ISOLATION` against the expectations. With the offline fakes it doesn't check wording.
  - `TestDataIntegrationTest` (4 tests) uploads the real PDFs into two fresh organizations and checks:
    - every page of every PDF is chunked under its own page number, with one unique phrase per page (18) found on exactly that page;
    - all 19 questions cite only the asking organization's documents with valid pages, and only that organization's excerpts reach the LLM; A4 and B3 (same words) cite Attendance_Policy p3 and Leave_Policy p3 respectively;
    - A3, A5–A9 and B2 produce exactly the expected decisions;
    - A12 and B7 are not found, and the LLM is never called for them.
  - The offline fake LLM now:
    - requests `policy_category` for policy questions (as the catalog tells the real model);
    - quotes the sentence that best matches the question.

    Two `AskPipelineIntegrationTest` assertions that assumed the old behaviour were updated. The direct-info test now asks a direct-info question, and the "model said not found" test checks that the audit log keeps the decision that ran.
  - Mutation checks (code restored afterwards):
    - shifting PDF page numbers by one fails the page test;
    - expecting strength 81 fails the decision test.
  - Run against `spring-boot:test-run` over HTTP:
    - `setup` loads both organizations, and a second run skips all 6 files.
    - `ask` gives 16/19 as expected. The three that differ come from the bag-of-words fake, not the data, and are explained in `test-questions.md`:
      - A11: the fake never says "not found";
      - B4: "work" pulls in the Remote Work Policy;
      - B6: scores 0.195 against the 0.20 threshold.
  - Full backend suite: 83 tests, all passing.
  - To verify on your side:
    1. Run `node scripts/demo-data.mjs setup` and then `ask` against your Neon + Bedrock backend.
    2. If A11, B4 or B6 still differ, calibrate `RETRIEVAL_MIN_SCORE` with `POST /api/dashboard/retrieval/preview`.
- [x] **Phase 13 — README.md**
  - The root `README.md` was rewritten as the final document, in the brief's order:
    1. **Setup:** prerequisites (Java 21, Node 20.19+, Neon, Bedrock model access); a table of every environment variable; backend, frontend and demo-data commands; the "remote database, no Docker" note; Neon cold starts with the HikariCP settings; running without AWS; the test suite and what its main tests prove.
    2. **Architecture:** a Mermaid component diagram, the components (frontend routes, widget, backend packages, data), and an ASCII diagram of the 9-step `/api/ask` flow with the LLM / System 1 split marked.
    3. **Knowledge base:** upload checks, chunking (page-bounded, ~400 tokens, 300–500, 15% overlap), Titan v2 embeddings, hybrid retrieval (0.7/0.3, top 5), the two-layer "no answer" threshold (0.20) and how to calibrate it, how page references are preserved end to end.
    4. **AI architecture:** which calls are LLM vs System 1; both LLM calls; the three rules; *why each decision is a rule, not a prompt*; parallelism; how recombination works. A three-decision example (test question A7) shows `decomposition_json` and `decisions_json` as stored in `qa_log`, plus the log lines per stage.
    5. **Security:** tenant isolation, with the six isolation tests named and linked to `docs/isolation-tests.md`; assistant-token generation, validation and rotation; authentication and route rules; secrets, error hygiene, prompt injection, XSS.
    6. **API:** endpoint table and error codes.
    7. **Known limitations and production improvements:** decisions taken where the brief left room (consolidating the running log), known limitations, and what production would add (async ingestion queue, S3, rate limiting, multi-region, per-organization rules, evaluation in CI, security and operations).
  - `docs/architecture.md`:
    - component diagram;
    - sequence diagrams for `/api/ask` (with the parallel decisions) and for upload;
    - the dashboard auth flow;
    - an ER diagram with the tenant keys and composite foreign keys;
    - a table of the LLM / System 1 boundary;
    - the development deployment.
  - Checks:
    - all five Mermaid diagrams render with Mermaid 11 in headless Chromium, and the overview was checked visually;
    - every relative link and anchor in the Markdown files resolves, except `docs/demo-script.md`, which arrives in Phase 14;
    - every behaviour the README states was re-checked against the code (log formats, defaults, error codes, test names).
- [x] **Phase 14 — Demo video script**
  - `docs/demo-script.md` is a timed outline of 13–14 minutes, in the assignment's four sections:
    - product walkthrough (4 min): register, upload and manage PDFs (including a rejected non-PDF and a delete), the assistant link and embed code, the widget embedded in `demo-external-page.html` with the cited page shown in the PDF, the public page, usage;
    - architecture (2.5 min): the component, sequence and data-model diagrams from `docs/architecture.md`;
    - AI decision flow (4 min): question A7 (BOOLEAN + CHOICE + SCORE) traced through the retrieval log, the decomposition JSON, the `System 1: 3 decision(s) in … ms` line, the orchestrator and rule code, `qa_log`'s two columns in Neon's SQL Editor, the assembled answer prompt, the final answer and the `/api/ask` response; then A8 for a missing fact;
    - multi-tenant isolation (2 min): B7 and A11 cross-questions ("not found"), A4 vs B3 (same words, different answers), token rotation breaking the old embed, and the isolation test run.

    Every step names the screen, the action, what to point at and what to say. A preparation checklist and a "what if it goes wrong" table are included.
  - The script never exposes chain-of-thought: it shows only the structured decomposition, the rule results and the answer.
  - To make "how the results are combined into the final prompt" visible, `BedrockLlmClient` has opt-in DEBUG logging:
    - `LOGGING_LEVEL_COM_ASSISTANT_LLM=DEBUG` logs each call's rendered user message and the model's text reply;
    - thinking blocks are discarded before logging;
    - it is off by default, because it logs visitors' questions.

    A new `BedrockLlmClientTest` case checks that the answer prompt is logged with its `<documents>` and `<decision_results>` blocks and that a thinking block never is. Mutation check: logging the raw response fails it. Both ways of turning the level on (environment variable and `.env` property) were checked against the running app.
  - `scripts/demo-data.mjs setup globex` (or `acme`) loads one organization, so Globex can be preloaded while Acme is created on camera.
  - Rehearsed against `spring-boot:test-run` and the Vite dev server in headless Chromium:
    - log in;
    - Assistant page (labels: Public link, Copy link, Open, Chat widget, Inline (iframe), Copy code, Regenerate link);
    - A7 on the public page ("How this was decided · 3 rule checks": Eligible, Financial, 80 / 100);
    - Usage;
    - B7 on Globex ("Not in the documents");
    - the widget on the demo external page answering A5 with a "Scholarship_Rules.pdf — Page 2" chip.

    Every label and log line the script names was checked against the app or the code.
  - Full backend suite: 84 tests, all passing.
  - To do on your side: rehearse against Neon + Bedrock (`setup`, then `ask A1 A4 A7 A8 A11 B3 B7`), then record.
