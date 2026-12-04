# AI Knowledge & Decision Assistant

A multi-tenant SaaS: an organization signs up, uploads PDFs as its knowledge base, and gets an
embeddable chat assistant that answers visitor questions from **that organization's documents
only**.

Every answer combines two kinds of AI, kept deliberately separate:

1. **LLM (Claude on Amazon Bedrock)** — question understanding/decomposition and final grounded
   answer generation.
2. **System 1 decision models (Easy Rules)** — fast, deterministic Boolean / Choice / Score rules
   evaluated in plain Java, never via an LLM call.

> Status: work in progress — see [`PROGRESS.md`](PROGRESS.md). Full setup, architecture, and
> security documentation will be written in Phase 13.

## Setup (so far)

Prerequisites: **Java 21**, **Node.js 20.19+** and a **Neon** project. Maven is optional; the
backend ships the Maven wrapper (`./mvnw`). The database is remote, so there is no local
database to install and no Docker.

1. Copy the environment template and fill in your values (see comments in the file):

   ```bash
   cp .env.example .env
   ```

   The backend reads `.env` from the repo root automatically; real environment variables
   override it.

2. Run the backend. Flyway creates the schema on first start (including
   `CREATE EXTENSION IF NOT EXISTS vector`):

   ```bash
   cd backend
   ./mvnw spring-boot:run
   ```

3. Check it is up:

   ```bash
   curl http://localhost:8080/actuator/health
   ```

   Expected: `{"status":"UP"}`.

4. Run the frontend (dashboard and public assistant page) in a second terminal:

   ```bash
   cd frontend
   npm install
   npm run dev
   ```

   Open http://localhost:5173 and register an organization. `APP_BASE_URL` in `.env` must be
   the frontend's address (default `http://localhost:5173`): the backend only accepts dashboard
   calls from that origin (CORS) and builds the public assistant link from it. If the backend
   isn't on `http://localhost:8080`, set `VITE_API_BASE_URL`.

### Neon cold starts

Neon's free tier suspends the database after about 5 minutes without queries. The first
request after that waits a few seconds while Neon resumes. The connection pool is tuned so this
is a slow request, not a failed one (`backend/src/main/resources/application.yml`):

| Setting | Value | Why |
|---|---|---|
| `maximum-pool-size` | 5 | Small pool; Neon's free tier has a low connection limit |
| `minimum-idle` | 0 | Let the pool drain when idle so Neon can suspend |
| `connection-timeout` | 30 s | Long enough to wait out a cold start |
| `idle-timeout` | 4 min | Close idle connections before Neon's ~5 min suspend |
| `max-lifetime` | 4 min 40 s | No connection outlives a suspend/resume cycle |
| `connection-test-query` | `SELECT 1` | A stale connection is detected and replaced before use |

### API (so far)

| Method | Path | Auth | Purpose |
|---|---|---|---|
| `POST` | `/api/auth/register` | public | Create an organization (+ its assistant); returns a JWT |
| `POST` | `/api/auth/login` | public | Log in; returns a JWT (24 h) |
| `GET` | `/api/dashboard/me` | JWT | Current organization's account details |
| `GET` | `/api/dashboard/documents` | JWT | List documents (status, pages, size, chunk count) + limits |
| `POST` | `/api/dashboard/documents` | JWT | Upload a PDF (multipart field `file`), processed synchronously |
| `GET` | `/api/dashboard/documents/{id}` | JWT | One document (status, pages, size, chunk count); another organization's is a 404 |
| `DELETE` | `/api/dashboard/documents/{id}` | JWT | Delete a document, its chunks and its stored file |
| `GET` | `/api/dashboard/assistant` | JWT | Assistant token, public URL, `<script>` and `<iframe>` embed code |
| `POST` | `/api/dashboard/assistant/regenerate` | JWT | Rotate the token; the old one stops working immediately |
| `POST` | `/api/dashboard/retrieval/preview` | JWT | `{"question"}` → the chunks retrieval would use, with every score (no LLM call) |
| `GET` | `/api/dashboard/usage` | JWT | Question counts (asked / answered / couldn't answer), a 14-day daily series (UTC), the latest 20 questions |
| `POST` | `/api/ask` | assistant token | Visitor question: `{"assistantToken","question"}` → answer, outcome, references, decisions |
| `GET` | `/api/public/assistants/{token}` | assistant token | Organization display name for the widget / public page |
| `GET` | `/widget.js` | public | The embeddable chat widget |
| `GET` | `/actuator/health` | public | Health check |

Errors always use one JSON shape: `{"error": "CODE", "message": "human-readable"}`; see
[Error handling](#error-handling).

```bash
curl -X POST localhost:8080/api/auth/register -H 'Content-Type: application/json' \
  -d '{"organizationName":"Acme University","email":"admin@acme.test","password":"a-long-password"}'
```

```bash
curl -X POST localhost:8080/api/dashboard/documents -H "Authorization: Bearer $JWT" \
  -F "file=@Scholarship_Rules.pdf"
```

### Knowledge base (so far)

Upload flow: validate → create the document as `PROCESSING` → store the file → extract text per
page (PDFBox) → chunk → embed each chunk (Titan Text Embeddings v2, 1024 dimensions) → save
chunks and mark `READY`. Any failure after the document is created marks it `FAILED` with a
reason the dashboard shows. A sweeper also fails anything left in `PROCESSING` for 15 minutes
(e.g. after a server restart).

| Check | Error code | HTTP |
|---|---|---|
| Org already has 10 documents | `DOCUMENT_LIMIT_EXCEEDED` | 409 |
| File empty / missing | `EMPTY_FILE` / `FILE_REQUIRED` | 400 |
| File over 10 MB | `FILE_TOO_LARGE` | 413 |
| Not a PDF (no `%PDF-` header) | `INVALID_FILE_TYPE` | 415 |
| Corrupt or password-protected PDF | `INVALID_PDF` | 400 |
| More than 20 pages | `PAGE_LIMIT_EXCEEDED` | 400 |

Chunking: whole sentences packed to ~400 estimated tokens (minimum 300, maximum 500), ending at
a paragraph break when possible, with ~15% sentence overlap between consecutive chunks. Chunks
never span two pages, so each one cites one exact page.

The AWS identity needs `bedrock:InvokeModel` on the Titan embedding model, with model access
enabled for it in the Bedrock console.

### Retrieval

Each question is answered from the asking organization's chunks only, found by **hybrid search**:

| Signal | How | Range |
|---|---|---|
| Vector similarity | Question embedded with Titan v2; `1 - (embedding <=> question)` (pgvector cosine distance) | −1…1, in practice 0…1 |
| Keyword relevance | Postgres full-text search: the question through `plainto_tsquery('english')` (stemming, stop words), its terms OR-ed so partial matches count, ranked by `ts_rank_cd(…, 32)` | 0…1 |
| **Hybrid score** | **0.7 × vector + 0.3 × keyword** | |

The top 5 chunks by hybrid score go to the LLM. If the best one scores below **0.20**, the
question is treated as not covered by the knowledge base, and the LLM isn't asked to answer
(the LLM can still decline when the chunks don't actually contain the answer).

The organization filter is inside the SQL (`chunks.organization_id` **and**
`documents.organization_id` = the org resolved from the assistant token or JWT), so another
org's rows are never read. Only `READY` documents are searched.

`RETRIEVAL_TOP_K` and `RETRIEVAL_MIN_SCORE` override the defaults. **Calibrate the threshold
with your real documents**: `POST /api/dashboard/retrieval/preview` shows every score for a
question. Titan's similarity range differs from the offline fake embedder's, so 0.20 is a
starting point, not a measured value. Typically, questions your documents answer should land
well above the threshold and unrelated ones well below.

```bash
curl -X POST localhost:8080/api/dashboard/retrieval/preview -H "Authorization: Bearer $JWT" \
  -H 'Content-Type: application/json' -d '{"question":"What GPA do I need for the merit scholarship?"}'
```

### LLM calls (Claude on Bedrock)

Two calls per answered question, both through the `LlmClient` interface
(`BedrockLlmClient`: AWS SDK v2 `InvokeModel` with an Anthropic Messages body,
`anthropic_version: bedrock-2023-05-31`). The prompts are plain-text files in
[`backend/src/main/resources/prompts/`](backend/src/main/resources/prompts):

| Call | Prompt files | Output |
|---|---|---|
| #1 Understanding | `decomposition-system.txt`, `decomposition-user.txt` | JSON: `question_type`, `intent`, the visitor's stated `facts`, and which named `decisions` apply. Constrained by a JSON schema (structured outputs) and parsed defensively; anything unusable falls back to "direct-info question, no decisions" |
| #2 Answer | `answer-system.txt`, `answer-user.txt` | Plain-text answer using only the retrieved excerpts and decision results, citing `DocumentName.pdf — Page N`, or exactly `NOT_IN_KNOWLEDGE_BASE` |

The answer's references are the retrieved pages it actually cites (an invented citation never
becomes a reference). If retrieval finds nothing relevant, neither call is made.

Set `BEDROCK_LLM_MODEL_ID` to an inference-profile ID your account can use, e.g.
`global.anthropic.claude-haiku-5-5` (see `.env.example`). Transient Bedrock errors are retried
once with backoff; after that the visitor gets `503 LLM_UNAVAILABLE` with a generic message, and
the details go to the server log (see [Error handling](#error-handling)).

### System 1 decisions (Easy Rules)

Structured decisions are **not** LLM calls. The LLM's decomposition only *names* the decisions
a question needs and extracts the facts the visitor stated; plain Java rules on
[Easy Rules](https://github.com/j-easy/easy-rules) compute them, in parallel, in under a
millisecond.

| Decision | Type | Rule class | Logic |
|---|---|---|---|
| `merit_eligibility` | BOOLEAN | `MeritScholarshipEligibilityRule` | eligible only if `year >= 2 && gpa >= 7.5 && !hasConflictingScholarship` (Sports Scholarship or another university-funded one) |
| `policy_category` | CHOICE | `PolicyCategoryRule` | one of `DISCIPLINARY` > `FINANCIAL` > `ACADEMIC` > `GENERAL`, the first whose keyword list matches a topic |
| `scholarship_strength` | SCORE | `ScholarshipStrengthScoreRule` | 0–100 = 50% GPA (gpa/10) + 20% year (min(year,4)/4) + 30% extracurricular (min(n,3)/3); 75+ strong, 50+ moderate |

Each decision is a few prioritised Easy Rules `Rule`s (for example
`merit_eligibility.missing_facts` → `.eligible` → `.not_eligible`); the engine fires the first
whose condition holds. Every result records its status (`DECIDED`, `INSUFFICIENT_FACTS` when a
required fact wasn't stated, or `ERROR`), value, reason, the facts it read and the rule that
fired. `DecisionFacts` turns the LLM's untyped JSON facts into typed Easy Rules `Facts`,
dropping values of the wrong type or range rather than guessing; a GPA on another scale is
rejected with a note, not converted.

`DecisionOrchestrator` runs the requested decisions as separate `CompletableFuture`s on its own
thread pool (they're independent: each reads only facts, never another decision's output), each
with its own `Facts`. A rule that throws or hangs (2 s timeout) becomes an `ERROR` result for
that decision alone. The scholarship example (year 3, GPA 8.2, holds a sports scholarship) gives
`merit_eligibility = false`, `policy_category = FINANCIAL`, `scholarship_strength = 66` in about
0.6 ms once warm.

### The `/api/ask` pipeline

`AskPipelineService.process(token, question)` runs these steps for every visitor question:

1. **Token → organization**, looked up in `assistants` on every call (unknown or rotated → 401).
2. **Validate** the question (empty → 400 `EMPTY_QUESTION`, over 1,000 characters → 400).
3. **Retrieve** the organization's top chunks (hybrid search). Nothing relevant → the "not in
   the knowledge base" answer, without calling the LLM.
4. **LLM call #1** (understand): question type, the visitor's facts, the decisions needed.
5. **System 1**: the rule engine runs the named decisions in parallel. Most direct-information
   questions name none and skip this step.
6. **LLM call #2** (answer): grounded in the chunks and the decision results.
7. **References**: the retrieved pages the answer cites.
8. **Audit**: one `qa_log` row and the `usage_events` (below).
9. **Respond**: `{answer, outcome, references, decisionsUsed}`.

```json
{
  "answer": "No — the Merit Scholarship can't be combined with … (Scholarship_Rules.pdf — Page 1)",
  "outcome": "ANSWERED",
  "references": [{ "document": "Scholarship_Rules.pdf", "page": 1 }],
  "decisionsUsed": [
    { "name": "merit_eligibility", "type": "BOOLEAN", "status": "DECIDED", "value": false,
      "rule": "merit_eligibility.not_eligible", "reason": "Not eligible: already holds the Sports Scholarship, …",
      "factsUsed": { "year": 3, "gpa": 8.2, "hasSportsScholarship": true }, "missingFacts": [] },
    { "name": "policy_category", "value": "FINANCIAL", "rule": "policy_category.financial", "…": "…" },
    { "name": "scholarship_strength", "value": 66, "rule": "scholarship_strength.score", "…": "…" }
  ]
}
```

**Audit trail.** Each `qa_log` row keeps the two halves of the pipeline in separate columns:
`decomposition_json` is what LLM call #1 produced (`questionType`, `intent`, `facts`, the
`decisions` it asked for) and `decisions_json` is what the rule engine produced (one result per
decision, with the rule that fired). A `NULL` column means that stage never ran; `[]` means it
ran with nothing to do. `usage_events` gets `QUESTION_ASKED` for every valid question, then
`ANSWERED` or `UNABLE_TO_ANSWER`, so asked = answered + unable. To see the last question:

```sql
SELECT question, jsonb_pretty(decomposition_json), jsonb_pretty(decisions_json), answer, references_json
FROM qa_log ORDER BY created_at DESC LIMIT 1;
```

The pipeline isn't one database transaction: the audit rows are written in their own short
transactions, so no pooled connection sits idle for the seconds Bedrock takes to answer. If a
stage fails, the row and an `UNABLE_TO_ANSWER` event are still written (with `answer` NULL), and
the visitor gets the clean JSON error for that failure. Each row's `outcome` column says how the
question ended: `ANSWERED`, `NOT_IN_KNOWLEDGE_BASE` or `FAILED`.

### Error handling

One `@RestControllerAdvice` turns every failure into `{"error": "CODE", "message": "..."}` with a
fitting status; the message is always safe to show, and the dashboard and visitor page show it
as-is. [`docs/error-handling.md`](docs/error-handling.md) lists every code with how to trigger it.
In short:

- Bad uploads are rejected before anything is stored: `INVALID_FILE_TYPE` (415), `INVALID_PDF`,
  `EMPTY_FILE`, `PAGE_LIMIT_EXCEEDED` (400), `FILE_TOO_LARGE` (413), `DOCUMENT_LIMIT_EXCEEDED` (409).
- `/api/ask`: `INVALID_ASSISTANT_TOKEN` (401), `EMPTY_QUESTION` / `QUESTION_TOO_LONG` (400).
  "Not in the knowledge base" is a normal 200 answer, never an error.
- Bedrock: throttling, 5xx and timeouts are retried once with backoff, permanent errors (access
  denied, wrong model) not at all; then `503 LLM_UNAVAILABLE`. AWS error text, ARNs and request
  IDs are logged, never returned. A database outage is `503 SERVICE_UNAVAILABLE`; a bug is
  `500 INTERNAL_ERROR`.
- A failing decision rule makes only that decision `ERROR`; the others and the answer still come
  back. A document whose processing fails ends `FAILED` with a stored reason, never stuck in
  `PROCESSING`.

[`scripts/error-checklist.sh`](scripts/error-checklist.sh) runs the checklist against a live
backend (`--bedrock-down` for the Bedrock failure cases); `ErrorHandlingChecklistIntegrationTest`,
`BedrockFaultsIntegrationTest` and `GlobalExceptionHandlerTest` automate it.

### Security and tenant isolation

Each organization's documents, questions and settings are invisible to every other
organization. The organization always comes from a credential, never from the request: the
signed JWT's subject on the dashboard, the assistant token on `/api/ask`. Every query filters by
`organization_id`, and a composite foreign key stops a chunk from being filed under another
organization's document. The LLM only sees what tenant-scoped retrieval returns, so isolation
doesn't depend on the model following instructions.

`MultiTenantIsolationIntegrationTest` proves it with two organizations from different domains
(details and results in [`docs/isolation-tests.md`](docs/isolation-tests.md)):

| Test | Result |
|---|---|
| `orgAsAssistantCannotAnswerFromOrgBsDocuments` | Org A's assistant, asked a question only org B's PDF answers, returns "not found in the knowledge base"; none of org B's text reaches the response, org A's log or the LLM (also with org B's sentence pasted verbatim, and in reverse) |
| `whenOrgAsAssistantDoesAnswerOnlyOrgAsExcerptsReachTheLlm` | A half-A, half-B question is answered from org A's documents only |
| `orgAsAssistantTokenIsRejectedByEveryDashboardEndpoint` | Org A's assistant token gets 401 from every `/api/dashboard/**` endpoint (listed at runtime), with no side effects |
| `orgAsJwtCannotFetchOrDeleteOrgBsDocumentsAndLearnsNothingAboutThem` | Org A's JWT gets 404 for org B's documents, identical to a nonexistent ID; org B's document is untouched |
| `everyOtherDashboardReadIsScopedToTheCallersOrganization` | Account, assistant, usage and retrieval preview show only org A's data |
| `editingOrUnsigningTheJwtCannotSwitchToAnotherOrganization` | A JWT edited to name org B, or with its signature stripped, gets 401 |

All six pass, and they fail when an organization filter is removed from the retrieval SQL or
the document lookup.

### Frontend

React 19 + TypeScript, built with Vite, styled with Tailwind CSS, routed with React Router
(`frontend/`). No component library: the few shared pieces (buttons, alerts, a confirm dialog
on the native `<dialog>` element, a copy button) are in `src/components/ui.tsx`.

| Route | Login | What it does |
|---|---|---|
| `/login`, `/register` | no | Organization sign-up and log-in, with field-level validation messages |
| `/dashboard/knowledge-base` | yes | Drag-and-drop or file-picker upload (several PDFs at once, uploaded one by one with a progress bar, then a "processing" state while the backend extracts and indexes them); list with status, pages, size and upload time; failure reasons; delete with confirmation; "3/10 documents" limit indicator. Files that break a limit are rejected before uploading |
| `/dashboard/assistant` | yes | Public link with copy and open buttons; `<script>` widget and `<iframe>` snippets with copy buttons; regenerate with a confirmation dialog; a warning while no document is ready |
| `/dashboard/usage` | yes | Totals, answer rate, a 14-day stacked bar chart (with a table view) and the latest 20 questions with their outcome, sources and answer |
| `/assistant/{token}` | no | The public chat page (also what the `<iframe>` snippet shows): answers with source chips such as "Scholarship_Rules.pdf — Page 2", a muted "not in the documents" style that isn't an error, a retryable error state, and a collapsible "How this was decided" list of the rule-engine results |

The session (JWT) is kept in `localStorage` and cleared at expiry or on any 401 from the
dashboard API, which sends the user back to log in.

```bash
cd frontend
npm run build      # type-check and production build into frontend/dist
npm run preview    # serve the build on http://localhost:5173
```

### Assistant and embed widget (so far)

Each organization has one assistant with a public token (`ast_…`). The dashboard API returns:

- a public URL, `{APP_BASE_URL}/assistant/{token}` (the standalone chat page in the frontend);
- a `<script>` snippet that loads `{API_BASE_URL}/widget.js`, a floating chat button for any
  website;
- an `<iframe>` snippet for the standalone page.

Regenerating replaces the token in place; the next request with the old token gets the same 401
as a token that never existed. See [`embed-widget/README.md`](embed-widget/README.md) for the
widget, and `embed-widget/demo-external-page.html` for a fictional customer site to paste the
snippet into.

### Running without AWS (development only)

`./mvnw spring-boot:test-run` starts the real app but swaps both Bedrock clients for offline
fakes that live in the test sources and are never packaged: a hashed bag-of-words embedder and a
canned "LLM" that pulls facts out of the question with regular expressions and quotes the
sentence of the best excerpt that best matches the question. Useful for UI work without AWS
credentials; the answers are placeholders, not model output.

### Running the tests

```bash
cd backend
./mvnw test
```

The integration tests need a real Postgres with pgvector (there is no in-memory substitute for
the `vector` type). They use `DATABASE_*` from `.env`, or `TEST_DATABASE_*` if set; a separate
Neon branch is a good choice. Tests roll back or clean up the rows they create. They never call
Bedrock: most use the offline fakes described above; `BedrockLlmClientTest` checks the exact
InvokeModel request and response handling against a mocked Bedrock client; and
`BedrockFaultsIntegrationTest` runs the real AWS SDK client, with the production retry and timeout
settings, against a local HTTP stub of the Bedrock API that injects throttling, 5xx, access-denied
and slow responses.

### Test data

[`test-data/`](test-data/README.md) has two fictional organizations with their own PDFs:

- **Acme University**: scholarship rules, an attendance policy and an academic calendar (10 pages).
- **Globex Corporation**: leave, remote-work and expense policies (8 pages).

It also has nineteen questions covering every category in the brief, each with its expected outcome, the pages to cite and the decisions that should run ([`test-data/test-questions.md`](test-data/test-questions.md)).

To load both organizations into a running backend, then ask every question and compare the results with the expectations:

```bash
node scripts/demo-data.mjs setup
```

```bash
node scripts/demo-data.mjs ask
```

`TestDataIntegrationTest` does the same in the automated suite, with the offline fakes.

## Decisions and known limitations (running log)

Choices made where the spec left room; consolidated in Phase 13.

- **Random UUID primary keys** everywhere, so ids that appear in URLs can't be guessed or
  enumerated.
- **Composite foreign keys pin denormalized `organization_id` columns** to their parent row's
  organization (`chunks` → `documents`, `qa_log` → `assistants`). A chunk can't be stored under a
  different org than its document, even by a bug in application code.
- **One assistant per organization** (`assistants.organization_id` is unique). Regenerating the
  token rotates it in place and sets `regenerated_at`.
- **Deleting a document removes it for good**, along with its chunks (`ON DELETE CASCADE`);
  there is no soft-delete flag.
- **`documents.error_message`** stores why processing failed, so the dashboard can show it.
- **No approximate vector index.** An org holds at most 10 documents × 20 pages (a few hundred
  chunks), so retrieval scores every one of that org's chunks exactly: fast, and nothing is
  missed. At larger scale: an HNSW index plus pgvector ≥ 0.8 iterative index scans, so the
  per-org filter doesn't starve the index of results.
- **JWTs use Spring Security's built-in support** (`oauth2-resource-server`, HS256 with
  `JWT_SECRET`) rather than a hand-written filter. Claims: `sub` = organization id, `email`,
  `iss`, 24 h expiry. The app refuses to start if `JWT_SECRET` is shorter than 32 bytes.
- **Dashboard endpoints get the organization id only from the JWT**, as an `OrgPrincipal`
  (`@AuthenticationPrincipal`). An org id in the body, path or query string is never used.
- **Bearer tokens are only read on `/api/dashboard/**`.** Public routes (`/api/auth/**`,
  `/api/ask`, `/api/public/**`) ignore the `Authorization` header; any route not listed is
  denied.
- **Registering also logs in**: `/register` returns the same JWT response as `/login`.
- **Login gives the same 401 for an unknown email and a wrong password**, and both paths run one
  bcrypt check, so responses don't reveal which emails are registered.
- **Assistant tokens** are 256 random bits from `SecureRandom`, base64url-encoded with an `ast_`
  prefix (47 characters) so a leaked token is easy to recognise.
- **CORS**: `/api/ask` and `/api/public/**` accept any origin (the widget runs on customer
  sites; no cookies are used). Other `/api` routes only accept the `APP_BASE_URL` origin.
- **Chunks never span pages.** Each chunk has one exact page number, so citations are precise;
  the cost is that a section running across a page break is split (overlap doesn't cross pages).
- **Token counts are estimated as characters / 4** while chunking; once embedded, Titan's own
  `inputTextTokenCount` is stored in `chunks.token_count`.
- **Embeddings are normalised** (`normalize: true`), which suits cosine distance.
- **Processing is synchronous** within the upload request (MVP). Embedding calls run 4 at a
  time; DB transactions are kept short and never wait on Bedrock. Production would use a queue
  and a worker.
- **Uploaded files are stored on local disk** at `{STORAGE_ROOT}/{orgId}/{documentId}.pdf`
  (default `backend/storage`), built from server-generated ids only. Production would use S3;
  `DocumentStorage` is the seam.
- **An upload that is accepted but then fails processing returns `201` with `status: FAILED`**
  and an `errorMessage`, because the document exists and is listed; validation failures return
  4xx and create nothing.
- **The document limit is enforced under a row lock** on the organization, so concurrent uploads
  can't push an org past 10 documents.
- **AWS credentials**: `AWS_ACCESS_KEY_ID`/`AWS_SECRET_ACCESS_KEY` (+ optional
  `AWS_SESSION_TOKEN`) are used when set, including from `.env`; otherwise the SDK's default
  chain (profile, SSO, instance role) applies.
- **`widget.js` is served by the backend** at `/widget.js` (copied from `embed-widget/` at build
  time) and sends questions to the origin it was loaded from, so the embed snippet only needs the
  token. `API_BASE_URL` (default `http://localhost:8080`) is the backend URL used in the snippet.
- **The widget renders in a Shadow DOM and inserts answers as text**, never HTML, so neither the
  host page nor model output can break or inject into it.
- **Invalid, missing and rotated assistant tokens all get the same 401** (`INVALID_ASSISTANT_TOKEN`)
  so probing reveals nothing. Tokens are looked up on every request, with no caching, which is
  what makes rotation immediate.
- **`/api/ask` responses carry an `outcome`** (`ANSWERED` or `NOT_IN_KNOWLEDGE_BASE`) so the
  widget can style "not found" as a neutral answer rather than an error.
- **Questions are limited to 1,000 characters** (`QUESTION_TOO_LONG`).
- **Hybrid retrieval weights: 0.7 vector / 0.3 keyword.** Vectors carry meaning (paraphrases,
  synonyms); keywords rescue exact terms embeddings blur, such as policy names, codes and
  numbers. The keyword query ORs the question's terms: AND-ing them (plain `plainto_tsquery`)
  would score 0 for any chunk missing a single word.
- **The relevance threshold (0.20) is a configurable starting point**, not calibrated against
  Titan in this build. The preview endpoint exists to calibrate it per deployment.
- **Embedding failures return 503 `AI_SERVICE_UNAVAILABLE`** with a generic message; the cause
  is logged, never returned.
- **LLM access is `InvokeModel` with a Messages body**, as the spec requires (AWS SDK v2
  `bedrockruntime`), rather than the Anthropic SDK's Bedrock client. No `temperature` is sent
  (current models reject sampling parameters); optional `effort` via `BEDROCK_LLM_EFFORT`.
- **Decomposition uses structured outputs** (`output_config.format` with a JSON schema built
  from the question-type enum and the decision catalog), and is still parsed defensively, since
  a refusal or a truncated reply can break the schema. `BEDROCK_LLM_STRUCTURED_OUTPUT=false`
  turns the schema off for models without the feature.
- **The decision catalog is one list in code** (`DecisionCatalog`), rendered into the
  decomposition prompt and used to filter the LLM's requests. The LLM can only *name* a
  decision; it never computes one.
- **Only facts the visitor states count.** The decomposition prompt forbids filling facts from
  the documents, so a decision is never made on facts the visitor didn't give.
- **"Not in the knowledge base" has two layers:** retrieval below the threshold (no LLM call at
  all), and the answer model replying `NOT_IN_KNOWLEDGE_BASE` when the excerpts don't actually
  answer. A model refusal is treated the same way.
- **Prompts treat documents and questions as data.** Excerpts are wrapped in labelled
  `<document>` tags and the system prompts tell the model not to follow instructions inside
  them, a basic prompt-injection defence for uploaded content.
- **Answers are plain text** (no Markdown), since the widget renders text, never HTML.
- **Bedrock calls retry once** (AWS SDK standard strategy, 2 attempts, exponential backoff with
  jitter on throttling, timeouts and 5xx; access denied or a wrong model ID is not retried).
  60 s per attempt and 130 s per call by default (`BEDROCK_ATTEMPT_TIMEOUT`,
  `BEDROCK_CALL_TIMEOUT`).
- **Visitors get one code for every Bedrock failure, `LLM_UNAVAILABLE`**, including a failure to
  embed the question with Titan: to them it is all "the assistant is unavailable". The log keeps
  the AWS status code, error, request ID and attempt count.
- **A database outage is `503 SERVICE_UNAVAILABLE`**, not a generic 500: with Neon's scale to
  zero the likeliest cause is a compute that didn't wake up within the connection timeout, which
  is temporary.
- **Unknown paths outside the API's routes answer 401**, not 404: everything not explicitly
  routed is denied, so the response doesn't reveal which paths exist.
- **Each System 1 decision is a prioritised rule set** with "fire the first applicable rule"
  semantics, which makes the decision table explicit (missing facts → specific outcomes →
  catch-all) and lets each result say which rule fired.
- **Missing facts are reported, not assumed**, except one documented default: a scholarship the
  visitor doesn't mention counts as not held, and the reason says "assumed none". The strength
  score counts a Sports Scholarship as one extracurricular activity.
- **Easy Rules swallows rule exceptions** (logs and moves on to the next rule). A rule listener
  records them and an error is final for that evaluation, so a crashing condition can't fall
  through to the catch-all rule and produce a confident wrong answer.
- **The decision rules encode the sample university's policy** (thresholds mirror
  `Scholarship_Rules.pdf` in the test data) and apply to every organization. A production
  version would store rule parameters per organization.
- **Rejected requests aren't counted as questions.** A bad token (401) or an empty question
  (400) writes no `usage_events`; every valid question writes `QUESTION_ASKED` plus exactly one
  of `ANSWERED` / `UNABLE_TO_ANSWER`.
- **`UNABLE_TO_ANSWER` includes failures**, not just "not in the knowledge base": the visitor
  wasn't answered either way. `qa_log.outcome` tells them apart (`NOT_IN_KNOWLEDGE_BASE` or
  `FAILED`).
- **Audit writes are best-effort.** If writing `qa_log` or `usage_events` fails, the error is
  logged and the visitor still gets the answer that was already produced.
- **A "not in the knowledge base" response returns no decisions**, even if the rule engine ran
  before the model declined: a decision with no grounded answer around it would read as an
  unexplained verdict. They're still in that question's `qa_log` row.
- **The dashboard keeps its JWT in `localStorage`.** Simple, and it survives reloads; the cost is
  that a successful XSS could read it. React escapes all rendered text and the app renders no
  HTML from the API, which keeps that risk low; an httpOnly cookie plus CSRF protection would be
  the production choice.
- **Uploads run one at a time** from the browser, because each upload request returns only
  after the backend has extracted and embedded the PDF. Parallel uploads would just compete for
  the same Bedrock rate limit.
- **Usage days are UTC calendar days**, so the chart is the same for every viewer.
- **One `.env` for backend and frontend.** Vite reads the repo-root `.env`, and only `VITE_*`
  variables are exposed to browser code, so database and AWS secrets never reach the bundle.
- **The usage page lists visitors' questions** (the organization's own data, from `qa_log`)
  because "what did people ask that we couldn't answer?" tells an organization which document to
  upload next.
- **Use Neon's direct endpoint, not the `-pooler` one**, in `DATABASE_URL`: Flyway's migration
  lock doesn't work reliably through PgBouncer in transaction mode.
- **Enabling pgvector needs an owner-level role.** Neon's default `neondb_owner` role can run
  `CREATE EXTENSION vector`. A restricted role can't; in that case enable it once in Neon's SQL
  Editor and the migration's `IF NOT EXISTS` skips it.

## Stack

Java 21 · Spring Boot 3.5 · Neon (PostgreSQL + pgvector) · Flyway · Apache PDFBox · Amazon
Bedrock (Titan Text Embeddings v2, Claude) · Easy Rules 4.1 · React + Vite
