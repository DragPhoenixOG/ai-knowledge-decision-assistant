# AI Knowledge & Decision Assistant

A multi-tenant SaaS. An organization signs up, uploads PDFs as its knowledge base, and gets an
embeddable chat assistant that answers visitors' questions from **that organization's documents
only**, citing the page each fact comes from.

Every answer combines two kinds of AI, kept deliberately separate:

1. **An LLM** (Claude on Amazon Bedrock) understands and decomposes the question, then writes the
   final grounded answer.
2. **System 1 decision models** (Easy Rules) make fast, deterministic Boolean, Choice and Score
   decisions in plain Java, never through an LLM call.

Application code, not a prompt, runs the rules on the facts the LLM extracted, and then hands
their results back to the LLM to explain.

| Document | What it covers |
|---|---|
| [`docs/architecture.md`](docs/architecture.md) | Component, sequence and data-model diagrams |
| [`docs/architect.md`](docs/architect.md) | Low-level design: every class, table, constant, prompt, wire format and known limitation |
| [`docs/isolation-tests.md`](docs/isolation-tests.md) | Multi-tenant isolation tests and their results |
| [`docs/error-handling.md`](docs/error-handling.md) | Every error code, how to trigger it, which test covers it |
| [`docs/demo-script.md`](docs/demo-script.md) | Timed outline for the demo video |
| [`docs/video/`](docs/video/README.md) | The recorded demo video (8:43, narrated, captioned) and its chapters |
| [`test-data/`](test-data/README.md) | Four fictional organizations and their PDFs, three demo logins (Vicky's Restro first), 34 test questions (plus Ash Hospitality's, kept as reference data) |

---

## Contents

1. [Setup](#setup)
2. [Architecture](#architecture)
3. [Knowledge base](#knowledge-base)
4. [AI architecture: LLM vs System 1](#ai-architecture-llm-vs-system-1)
5. [Security](#security)
6. [API](#api)
7. [Known limitations and production improvements](#known-limitations-and-production-improvements)

---

## Setup

### Prerequisites

| You need | Notes |
|---|---|
| **Java 21** | The backend ships the Maven wrapper (`./mvnw`), so Maven itself is optional |
| **Node.js 20.19+** | For the React frontend (Vite 7) and the demo-data script |
| **A Neon account** and a project's connection string | Hosted serverless PostgreSQL. The app enables `pgvector` itself on first start |
| **An AWS account with Amazon Bedrock access** | In one region, enable model access for **Titan Text Embeddings v2** and a **Claude** model. The IAM identity needs `bedrock:InvokeModel` on both |

**The database is remote. There is no local database to install, and no Docker.** The backend
connects to Neon over TLS, and the AI runs on Bedrock. Your machine runs only the Spring Boot
backend and the Vite dev server.

### 1. Configure

```bash
cp .env.example .env
```

Fill in `.env`, using the comments in [`.env.example`](.env.example). The backend reads it from
the repository root automatically (real environment variables take precedence), and Vite reads
only its `VITE_*` entries. **`.env` holds live credentials and is gitignored. Never commit it.**

| Variable | Required | What it is |
|---|---|---|
| `DATABASE_URL` | yes | Neon JDBC URL: `jdbc:postgresql://ep-….<region>.aws.neon.tech/<db>?sslmode=require`. Use the **direct** host, not `-pooler` (Flyway's migration lock needs a session) |
| `DATABASE_USER`, `DATABASE_PASSWORD` | yes | Neon role and password. `neondb_owner` can create the `vector` extension; a restricted role needs it enabled once in Neon's SQL Editor |
| `AWS_REGION`, `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY` | yes* | Read by the AWS SDK. *Or any source in the SDK's default chain: profile, SSO, instance role. `AWS_SESSION_TOKEN` for temporary keys |
| `BEDROCK_EMBEDDING_MODEL_ID` | yes | `amazon.titan-embed-text-v2:0` (1024 dimensions, matching the `vector(1024)` column). `cohere.embed-english-v3` or `cohere.embed-multilingual-v3` also work, e.g. on accounts that can't call Titan. After changing the model, re-upload every document |
| `EMBEDDING_PROVIDER` | no | `bedrock` (default): `BEDROCK_EMBEDDING_MODEL_ID` on Bedrock. `local`: a small model running inside the backend, for accounts that can't call Bedrock's embedding models. See [Local embeddings](#local-embeddings) |
| `BEDROCK_LLM_MODEL_ID` | yes | A Claude **inference profile** your account can call, e.g. `global.anthropic.claude-haiku-5-5`. List yours with `aws bedrock list-inference-profiles`. Not hard-coded |
| `LLM_PROVIDER` | no | `bedrock` (default): Claude via the AWS SDK. `bedrock-openai`: any model on Bedrock's OpenAI-compatible endpoint (e.g. `deepseek.v3.2`) with a Bedrock API key, for accounts that can't call Claude. See [LLM providers](#llm-providers) |
| `LLM_BASE_URL`, `AWS_BEARER_TOKEN_BEDROCK` | with `bedrock-openai` | The endpoint (default `https://bedrock-mantle.us-east-1.api.aws/v1`) and the Bedrock API key |
| `JWT_SECRET` | yes | At least 32 random bytes (`openssl rand -base64 48`). The app refuses to start with a shorter one |
| `APP_BASE_URL` | yes | The frontend's URL (default `http://localhost:5173`). Used for CORS and to build each assistant's public link |
| `API_BASE_URL`, `VITE_API_BASE_URL` | no | The backend's public URL for embed snippets and the frontend (default `http://localhost:8080`) |
| `RETRIEVAL_TOP_K`, `RETRIEVAL_MIN_SCORE` | no | Chunks per question (5) and the "no answer" threshold (0.20 with Bedrock embeddings, 0.35 with local ones); see [Retrieval](#retrieval) |
| `ASK_HISTORY_TURNS` | no | Earlier questions and answers used to read a follow-up question (3; 0 turns memory off). See [Conversation memory](#conversation-memory) |
| `ASK_PARALLEL_ANSWER` | no | Start the answer call together with LLM call #1 (`true`, default) or after it (`false`). See [Response time](#response-time) |
| `CITED_PAGE_LINKS`, `CITED_PAGE_LINK_TTL` | no | Whether a reference links to its cited page (`true`) and how long a link works (`24h`). See [Document access](#document-access) |
| `BEDROCK_LLM_EFFORT`, `BEDROCK_LLM_STRUCTURED_OUTPUT` | no | Optional reasoning effort; structured outputs for LLM call #1 (on by default) |
| `BEDROCK_ATTEMPT_TIMEOUT`, `BEDROCK_CALL_TIMEOUT` | no | Per attempt (60 s) and per call including the retry (130 s) |
| `STORAGE_ROOT` | no | Where uploaded PDFs are stored (default `backend/storage`) |
| `TEST_DATABASE_*` | no | A separate database for `./mvnw test`, e.g. a Neon branch |

### 2. Run the backend

```bash
cd backend
./mvnw spring-boot:run
```

On first start, Flyway creates the schema, including `CREATE EXTENSION IF NOT EXISTS vector`.
Check that it is up:

```bash
curl http://localhost:8080/actuator/health
```

Expected: `{"status":"UP"}`.

### 3. Run the frontend

In a second terminal:

```bash
cd frontend
npm install
npm run dev
```

Open http://localhost:5173 and register an organization. To use the demo organizations instead,
load the test data from the repository root:

```bash
node scripts/demo-data.mjs setup
```

This creates **Vicky's Restro** (the main demo organization), **Acme University** and **Globex
Corporation**, uploads their PDFs, and prints their logins and assistant URLs.
`node scripts/demo-data.mjs ask` then asks the 34 test questions and
compares each response with its expected result; see [`test-data/`](test-data/README.md).

To build the frontend for production:

```bash
cd frontend
npm run build
```

### Neon cold starts

Neon's free tier suspends the database after about 5 minutes without queries, and **the first
request after that takes a few extra seconds** while it resumes. The connection pool
(`backend/src/main/resources/application.yml`) is tuned so this is a slow request, not a failed
one:

| HikariCP setting | Value | Why |
|---|---|---|
| `maximum-pool-size` | 5 | Neon's free tier has a low connection limit |
| `minimum-idle` | 0 | Let the pool drain when idle so Neon can suspend |
| `connection-timeout` | 30 s | Long enough to wait out a cold start |
| `idle-timeout` | 4 min | Close idle connections before Neon's ~5-minute suspend |
| `max-lifetime` | 4 min 40 s | No connection outlives a suspend/resume cycle |
| `connection-test-query` | `SELECT 1` | A stale connection is detected and replaced before use |

If Neon still doesn't answer within 30 seconds, the request gets `503 SERVICE_UNAVAILABLE`,
which is retryable, rather than a generic 500.

### Running without AWS (development only)

`./mvnw spring-boot:test-run` starts the real app with both Bedrock clients swapped for offline
fakes. The fakes live in the test sources and are never packaged:

- a hashed bag-of-words "embedder";
- a canned "LLM" that pulls facts out of the question with regular expressions and quotes the best-matching sentence.

It is useful for UI work without credentials. The decision values are real, because the rules
run as usual, but the answers are placeholders.

### Running the tests

```bash
cd backend
./mvnw test
```

There are 84 tests. The integration tests need Postgres with pgvector (there's no in-memory
substitute for the `vector` type). They use `TEST_DATABASE_*` if set, otherwise `DATABASE_*`, and
they clean up the rows they create.

No test calls Bedrock:

- most use the offline fakes;
- `BedrockLlmClientTest` checks the exact InvokeModel requests;
- `BedrockFaultsIntegrationTest` runs the real AWS SDK client against a local HTTP stub of Bedrock that injects throttling, 5xx, access-denied and slow responses.

Highlights:

| Test | What it proves |
|---|---|
| `MeritScholarshipEligibilityRuleTest`, `PolicyCategoryRuleTest`, `ScholarshipStrengthScoreRuleTest` | Each rule's positive, negative and edge cases, against `Facts` directly (no LLM, no HTTP) |
| `DecisionOrchestratorTest` | The three decisions run on separate threads, are independent, and finish in milliseconds; a failing rule only affects its own decision |
| `AskPipelineIntegrationTest` | The 9-step pipeline end to end, with the LLM's and the rules' output stored separately in `qa_log` |
| `MultiTenantIsolationIntegrationTest` | Six isolation attacks, each failing as it should ([details](docs/isolation-tests.md)) |
| `TestDataIntegrationTest` | The real test PDFs: page numbers survive extraction, all 34 questions stay inside their organization, and decision values match |
| `ErrorHandlingChecklistIntegrationTest`, `BedrockFaultsIntegrationTest` | Every failure mode returns a clean `{"error","message"}` |

---

## Architecture

```mermaid
flowchart LR
    subgraph Browsers
        DASH["Dashboard<br/>React + Vite"]
        PAGE["Public assistant page<br/>/assistant/{token}"]
        WIDGET["widget.js<br/>on a customer's site"]
    end
    subgraph Backend["Spring Boot backend"]
        SEC["Spring Security<br/>JWT on /api/dashboard/**"]
        DASHC["auth/ + dashboard/<br/>accounts, documents,<br/>assistant, usage"]
        TENANT["tenant/<br/>assistant tokens"]
        KB["knowledgebase/<br/>PDFBox, chunker,<br/>embeddings, hybrid search"]
        PIPE["pipeline/<br/>AskPipelineService"]
        LLM["llm/<br/>BedrockLlmClient"]
        DEC["decision/<br/>System 1: Easy Rules"]
    end
    DB[("Neon<br/>PostgreSQL + pgvector")]
    DISK[("Local disk<br/>PDF files")]
    subgraph Bedrock["Amazon Bedrock"]
        TITAN["Titan Embeddings v2"]
        CLAUDE["Claude"]
    end
    DASH -- JWT --> SEC --> DASHC
    PAGE -- "assistant token" --> PIPE
    WIDGET -- "assistant token" --> PIPE
    DASHC --> KB
    PIPE --> TENANT
    PIPE --> KB
    PIPE --> LLM
    PIPE --> DEC
    KB --> TITAN
    KB --> DISK
    LLM --> CLAUDE
    DASHC --> DB
    TENANT --> DB
    KB --> DB
    PIPE --> DB
```

[`docs/architecture.md`](docs/architecture.md) has the full component diagram, sequence diagrams
for asking and uploading, and the data model. [`docs/architect.md`](docs/architect.md) goes down to
classes, methods and constants.

### Components

**Frontend** (`frontend/`): React 19, TypeScript, Vite, Tailwind, React Router.

| Route | Login | What it does |
|---|---|---|
| `/register`, `/login` | no | Organization sign-up and log-in |
| `/dashboard/knowledge-base` | yes | Upload PDFs by drag-and-drop or file picker (several at once, with progress and a processing state). The list shows status, pages, size, upload time and failure reasons. Delete with confirmation. A "3/10 documents" indicator shows the limit |
| `/dashboard/assistant` | yes | The public link (copy and open), the `<script>` and `<iframe>` embed snippets, and token regeneration |
| `/dashboard/usage` | yes | Totals and answer rate, a 14-day chart, and the latest questions with outcome, sources and answer. The questions can be filtered to **Couldn't answer** (not in the documents, or an AI error) or **Answered**, and "Show more" lists up to 100 |
| `/assistant/{token}` | no | The public chat page. Answers appear as they are written, with numbered citations ([1]) and a Sources list ("Scholarship Rules · p. 2") whose links open the cited page, a neutral "not in the documents" style, and a collapsible "How this was decided" list of rule results |

**Embed widget** (`embed-widget/widget.js`, served by the backend at `/widget.js`):

- It is one dependency-free script. A customer pastes `<script src=".../widget.js" data-assistant-token="ast_…" async></script>` into any page and gets a floating chat button.
- It renders inside a Shadow DOM and inserts answers as text, never HTML.
- Two fictional customer sites to try it on: [`embed-widget/demo-restaurant-page.html`](embed-widget/demo-restaurant-page.html) (Vicky's Restro, used in the demo video) and [`embed-widget/demo-external-page.html`](embed-widget/demo-external-page.html) (Acme University).

**Backend** (`backend/`): one Spring Boot 3.5 application, organized by responsibility.

| Package | Responsibility |
|---|---|
| `config/` | Security rules, CORS, Bedrock clients (retry and timeouts), typed settings |
| `auth/` | Registration, login (bcrypt), JWT issue and verification |
| `tenant/` | Organizations and their assistant: token generation, rotation, resolution |
| `dashboard/` | The organization's API: documents, assistant, usage, retrieval preview, account |
| `knowledgebase/` | PDF validation and extraction, chunking, embeddings, hybrid retrieval, file storage |
| `llm/` | `LlmClient` and `BedrockLlmClient`: the only code that calls Claude. Prompt templates |
| `decision/` | **System 1**: decision catalog, typed facts, Easy Rules rules, parallel orchestrator |
| `pipeline/` | `/api/ask` and `/api/ask/stream`: runs the stages, combines their output, builds references, streams the answer, writes the audit trail |
| `common/` | One JSON error shape for every failure |

**Data:**

- **Neon** holds `organizations`, `assistants`, `documents`, `chunks` (text, page number, `vector(1024)` embedding, `tsvector`), `usage_events` and `qa_log`.
- **Uploaded files** are stored on local disk at `storage/{orgId}/{docId}.pdf`.

### Request flow: a visitor asks a question

```
 Visitor question + assistant token            POST /api/ask
        │
 1  Organization identification     token → organization (DB lookup on every call; else 401)
 2  Validation                      empty → 400, over 1,000 characters → 400
        │
 3  Knowledge retrieval             embed the question (Titan) → hybrid search over THIS
        │                           organization's chunks → top 5 + best score
        ├─ best score < 0.20 ──────▶ "I couldn't find the answer…"   (no LLM call)
        │
 4  LLM call #1: understand         Claude → {question_type, intent, facts, decisions[]}
        │                           (names decisions; never computes them)
 5  System 1: decide                Easy Rules, one thread per requested decision
        │      ┌──────────────┬──────────────┬───────────────────┐
        │      │ BOOLEAN      │ CHOICE       │ SCORE             │   parallel, ~1 ms,
        │      │ merit_       │ policy_      │ scholarship_      │   no network
        │      │ eligibility  │ category     │ strength          │
        │      └──────────────┴──────────────┴───────────────────┘
 6  Combination                     excerpts ("Doc.pdf — Page N") + decision results (JSON)
        │                           in separate blocks of the answer prompt
 7  LLM call #2: answer             Claude → cited plain-text answer, or NOT_IN_KNOWLEDGE_BASE
        │                           (started alongside step 4; redone if step 5 had decisions;
        │                           streamed to the visitor as it is written: /api/ask/stream)
 8  References                      the retrieved pages the answer actually cites
 9  Audit + respond                 qa_log (decomposition_json | decisions_json | answer) +
        │                           usage_events
        ▼
 {answer, outcome, references[{document, page}], decisionsUsed[...]}
```

`AskPipelineService` is the only class that touches every stage. It holds no AI logic; it passes
each stage's output to the next. The other flows:

- **Upload:** validate → store → extract per page → chunk → embed → READY, all within the request. See [Knowledge base](#knowledge-base).
- **Dashboard:** JWT → organization → organization-scoped queries.

All three are drawn in [`docs/architecture.md`](docs/architecture.md).

---

## Knowledge base

### Upload and processing

The upload runs `validate → record as PROCESSING → store the file → extract text per page
(PDFBox) → chunk → embed (Titan, 4 at a time) → save chunks → READY`, synchronously within the
upload request. Any failure after the row exists marks the document `FAILED` with a reason the
dashboard shows. A sweeper also fails anything left `PROCESSING` for 15 minutes, for example
after a restart.

A `FAILED` document has a **Retry** button (`POST /api/dashboard/documents/{id}/retry`). It
processes the PDF stored at upload again, so a temporary failure such as an embedding outage
needs no new upload; the document keeps its place and ends `READY` or `FAILED` with a new reason.
An upload that never reached the server, or got a 5xx, can also be retried from its row in the
upload list. Files the server rejected (wrong type, too large, too many pages) can't: they need
a different file.

| Check | Error code | HTTP |
|---|---|---|
| Organization already has 10 documents (checked under a row lock) | `DOCUMENT_LIMIT_EXCEEDED` | 409 |
| No file, or an empty file | `FILE_REQUIRED` / `EMPTY_FILE` | 400 |
| File over 10 MB | `FILE_TOO_LARGE` | 413 |
| Not a PDF (no `%PDF-` header) | `INVALID_FILE_TYPE` | 415 |
| Corrupt or password-protected PDF | `INVALID_PDF` | 400 |
| More than 20 pages | `PAGE_LIMIT_EXCEEDED` | 400 |
| No extractable text (scanned images; there is no OCR) | document `FAILED` with that reason | 201 |

### Chunking

Text is chunked **one page at a time**, so a chunk never spans two pages.

- **Packing:** whole sentences are packed to a target of **~400 tokens** (minimum 300, maximum 500), preferring to end at a paragraph break.
- **Overlap:** consecutive chunks on the same page overlap by **~15%** (whole sentences), so a fact near a boundary is retrievable from either side.
- **Token counts:** while chunking, tokens are estimated as characters ÷ 4. After embedding, Titan's own token count is stored.
- **Short pages:** a short page, like most of the test PDFs, becomes a single chunk.

### Embeddings

The model is **Amazon Titan Text Embeddings v2** (`amazon.titan-embed-text-v2:0`):

- vectors have 1024 dimensions and are normalized;
- they are stored in a pgvector `vector(1024)` column;
- chunks and questions are embedded the same way.

**Cohere Embed v3** (`cohere.embed-english-v3`, `cohere.embed-multilingual-v3`) is supported as an
alternative, for Bedrock accounts that can't call Titan. It also returns 1024 dimensions, so the
schema is unchanged. Chunks are sent with `input_type: search_document` and questions with
`search_query`, as Cohere recommends for retrieval. Vectors from the two models can't be compared,
so after switching, delete and re-upload every document. `RETRIEVAL_MIN_SCORE` may also need
recalibrating, because the two models' similarity scores have different ranges.

### Local embeddings

With `EMBEDDING_PROVIDER=local`, embeddings come from **BGE small en v1.5** (quantized, run through
ONNX Runtime by LangChain4j) inside the backend process: no AWS call, no cost, no text leaves the
server. It exists for AWS accounts that are refused Bedrock's embedding models, such as those on
the AWS Free plan. The model is a Maven dependency (about 25 MB), so there is nothing to install.

- It returns 384 dimensions, padded with zeros to fill the `vector(1024)` column. Padding changes
  neither vector lengths nor dot products, so cosine similarity is exactly that of the 384-dimension
  vectors, and the schema is unchanged.
- Questions get BGE's retrieval instruction ("Represent this sentence for searching relevant
  passages: "); chunks are embedded as is.
- Its similarity scores run higher than Titan's, so the default "no answer" threshold is **0.35**.
  On the committed test data, every answerable question scores at least 0.43 and most uncovered
  ones below 0.35. Three uncovered questions score above it (0.38 to 0.59); the answer model
  replies "not in the knowledge base" for those. The threshold is set low on purpose, so that
  vaguely worded questions still reach the model (`LocalEmbeddingRetrievalIntegrationTest`).
- It is an English model, smaller than Titan; retrieval is good on this project's documents but
  Titan or Cohere remain the better choice where the account allows them.

### LLM providers

The two LLM calls (understanding the question, writing the answer) go through the `LlmClient`
interface. Two implementations share the same prompts, decomposition parser, and handling of
refusals, truncation and "not in the knowledge base" (`AbstractLlmClient`); `LLM_PROVIDER` picks one:

| `LLM_PROVIDER` | Client | Calls | Auth |
|---|---|---|---|
| `bedrock` (default) | `BedrockLlmClient` | Claude, `InvokeModel` with an Anthropic Messages body | IAM keys (AWS SDK) |
| `bedrock-openai` | `OpenAiCompatibleLlmClient` | any model on Bedrock's OpenAI-compatible Chat Completions endpoint, e.g. `deepseek.v3.2` | Bedrock API key (`AWS_BEARER_TOKEN_BEDROCK`) |

The second exists because some AWS accounts, such as those on the AWS Free plan, are refused
Claude on Bedrock (`ValidationException: Operation not allowed`) but can call open-weight models
through the OpenAI-compatible endpoint. Both clients retry throttling, 5xx and timeouts once and
turn every other failure into `LLM_UNAVAILABLE`. With `bedrock-openai`, the decomposition call asks
for a JSON schema through `response_format`; a model that rejects it is asked again without one,
and the reply is parsed defensively. Answer quality depends on the model chosen: the prompts were
written for Claude.

Only `bedrock-openai` streams the answer (`"stream": true`, see [Streaming the answer](#streaming-the-answer)).
`BedrockLlmClient` uses `InvokeModel`, which returns the whole answer at once, so with it a streamed
answer arrives in one piece when it is finished.

### Retrieval

Retrieval is a **hybrid search** over the asking organization's `READY` chunks only, done in one
SQL statement:

| Signal | How | Weight |
|---|---|---|
| Vector similarity | `1 - (embedding <=> question_embedding)`, pgvector cosine | **0.7** |
| Keyword relevance | Postgres full text: the question through `plainto_tsquery('english')` (stemming, stop words), terms OR-ed so partial matches count, ranked with `ts_rank_cd(…, 32)` into [0, 1) | **0.3** |

The top **5** chunks by hybrid score are passed to the LLM.

Why both signals:

- **Vectors** catch paraphrases ("Do I qualify…" finds "eligible only if…").
- **Keywords** rescue exact terms that embeddings blur: names, codes, numbers.

There is no approximate index. An organization has at most 10 documents × 20 pages, a few
hundred chunks, so every chunk is scored exactly.

### The "no answer" threshold

There are two layers:

1. **Retrieval.** If the best hybrid score is below **0.20** (`RETRIEVAL_MIN_SCORE`; 0.35 with
   [local embeddings](#local-embeddings)), the
   question counts as not covered. The visitor gets *"Sorry, I couldn't find the answer to that in
   {Organization}'s documents. I can help with questions about…"*, listing the organization's
   document titles, with `outcome: NOT_IN_KNOWLEDGE_BASE`, and **neither LLM call is made**.
2. **The answer model.** If the excerpts are related but don't contain the answer, the model
   replies exactly `NOT_IN_KNOWLEDGE_BASE` and the visitor gets the same message.

"Not found" is a normal 200 response, styled neutrally, never an error.

**Small talk** is answered before any search. A message that is only a greeting, thanks, a
goodbye or "who are you?" gets a friendly reply naming the organization and the topics its
documents cover, with no LLM call and no references. "Hi, what time do you open?" is still a
question and goes through the normal pipeline.

**References are only pages the answer cites.** An answer that cites nothing, such as one saying
the documents don't cover part of a question, has no links.

0.20 is a starting point, not a value calibrated against Titan. To calibrate it for your
documents, `POST /api/dashboard/retrieval/preview` (with a dashboard JWT) shows every chunk's vector,
keyword and hybrid scores for a question, without calling the LLM. Questions your documents
answer should land well above the threshold, and unrelated ones well below.

### Conversation memory

The widget and the assistant page keep the chat in the browser and send the last **3** questions
and answers with each new question (`history` in `POST /api/ask`). The server stores no
conversation. A follow-up such as "What do they do?" after "What is Ash Hospitality?" works
because the history is used twice:

1. **Retrieval.** A question with history is searched twice: on its own, and after the visitor's
   last two questions ("What is Ash Hospitality? What do they do?"). Each chunk keeps its better
   score. On the test data the follow-up scores 0.35 alone (not found) and 0.75 in context
   (the About page). A question on a new topic still finds its own chunks through the first search.
2. **Both LLM calls** get the turns in a `<conversation>` block. The prompts say what it is for:
   working out what "they" or "that fee" refers to. It is **not a source**. Facts still come only
   from the documents, and the visitor's own facts only from their own questions, never from
   earlier answers.

The history comes from the client, so it is untrusted. The server keeps only the last 3 turns,
cuts earlier answers to 2,000 characters, and makes sure a turn can't close its prompt tags. Only
the question itself is written to `qa_log`. **New chat** starts over.

### How page references are preserved

1. PDFBox extracts **each page separately**, using PDF page numbers (1 = first page).
2. The chunker works within a page, so every chunk has exactly one `page_number`.
3. Retrieved chunks reach the LLM labelled with their citation, e.g.
   `<document source="Scholarship_Rules.pdf — Page 2">`. The prompt requires citing in exactly
   that form.
4. `Citations` matches the answer's citations against the chunks that were actually retrieved.
   Only those become `references`, so a page the model invents is never shown as a source.
5. Each matched citation is replaced in the answer by a numbered marker, `[1]`, `[2]`, in order
   of first mention. Each reference carries its `number`, a readable `title`
   ("Booking and Cancellation Policy") and a `url` that opens the cited page
   (`…/documents/{id}/pages/2?expires=…&signature=…`, see [Document access](#document-access)).
   The widget and the assistant page show the markers as small links and list the sources
   below the answer.

Answers use light formatting: short paragraphs, `- ` bullets, and `**bold**` for key amounts,
times and outcomes. The clients render only that subset, building elements from the text; they
never insert the answer as HTML.


`TestDataIntegrationTest` checks this with the real test PDFs. One distinctive phrase per page
(18 pages) must be found in a chunk on exactly that page.

---

## AI architecture: LLM vs System 1

### Which calls are which

| Step | Kind | Where | Input → output |
|---|---|---|---|
| Embed question | Embedding model (Titan) | `BedrockEmbeddingClient` | question → vector |
| **LLM call #1: understand** | **LLM** (Claude) | `BedrockLlmClient.understand` | question + excerpts + decision catalog → `{question_type, intent, facts, decisions[]}` |
| **Structured decisions** | **System 1** (Easy Rules, plain Java) | `DecisionOrchestrator` + rules | typed facts → `DecisionResult` (value, reason, rule fired) |
| **LLM call #2: answer** | **LLM** (Claude) | `BedrockLlmClient.generateAnswer` | excerpts + decision results + question → cited answer |

So an answered question makes two LLM calls. A question with nothing relevant makes none. No
decision is ever computed by a model.

### Response time

Retrieval takes tens of milliseconds. Nearly all of a question's time is spent in the two LLM
calls, so they overlap where that is safe:

- The answer call depends on call #1 only through the decision results. Most questions need no
  decision, so the answer call starts **at the same time as call #1**, with no decisions.
- If call #1 asks for no decision, that answer is used. Its prompt is exactly what it would have
  been had it waited for call #1.
- If call #1 does ask for decisions, the early answer is cancelled, System 1 runs, and the answer
  is written again with the results. A model never explains a decision it hasn't been given.

So a question costs about the longer of the two calls instead of both added together. With a
stand-in model taking 2 s to analyse and 3 s to answer, a question took **3.1 s instead of 5.1 s**.
Decision questions take as long as before, and pay for one extra, partly generated, call.
`ASK_PARALLEL_ANSWER=false` turns this off, for example when a low request quota makes two
concurrent calls get throttled.

Every question logs where its time went:

```
Ask for organization …: ANSWERED in 3124 ms (0 earlier turn(s), 0 decision(s), 1 reference(s);
  retrieval 24 ms, analysis 2100 ms, answer +977 ms (started in parallel))
```

Each LLM call's line shows its tokens. With the OpenAI-compatible provider it also shows
`reasoning_tokens` when the model reports hidden thinking, which is usually the biggest single
cause of a slow answer. In that case pick a model that doesn't think, or thinks less.

If a model rejects the decomposition's JSON schema, it is asked again without one, and from then
on it is sent no schema, so later questions don't wait for the rejected request.

### Streaming the answer

The assistant page and the widget ask through `POST /api/ask/stream`, which sends the answer while
the model is still writing it, as server-sent events. The request body is the same as `/api/ask`'s.

| Event | Data | Sent |
|---|---|---|
| `answer` | `{"text","references"}`: the whole answer so far, citations already numbered | repeatedly, at most every 40 ms |
| `done` | the same response as `/api/ask` | once, at the end; it replaces the streamed text |
| `error` | the same error body as `/api/ask` (`LLM_UNAVAILABLE`, …) | instead of `done` |

Each `answer` event carries the whole text so far rather than the new words, so a missed or merged
event can't garble the answer. What streams is always the answer that will be used:

- **Only the answer that will be used is shown.** The early answer (above) stays hidden until
  call #1 asks for no decision. If decisions are needed, it is thrown away unseen and the answer
  rewritten with the decision results streams instead.
- **The "not in the knowledge base" reply never shows half-written.** Nothing is streamed while
  the text could still be `NOT_IN_KNOWLEDGE_BASE`, and the standard message arrives with `done`.
- **Citations appear whole.** A label is held back from its "(" until it closes, then shown as a
  numbered marker such as [1]. A leading `<think>` block is hidden.

With a stand-in model that analyses in 1.5 s and writes a 7 s answer, the first words appeared
after **1.6 s** (when call #1 finished) instead of the whole answer after 7.3 s.

Problems found before the answer starts (an unknown token, an empty or too long question) are
ordinary JSON errors with the same status codes as `/api/ask`. A model call that fails after text
has been shown isn't retried, because the visitor would see the text twice. Before any text, the
usual single retry applies. A visitor who closes the page doesn't stop the LLM call: the answer
is finished and audited as usual. Both clients fall back to `/api/ask` on a server without the
stream endpoint.

### LLM call #1: understanding and decomposition

The prompts are text files in
[`backend/src/main/resources/prompts/`](backend/src/main/resources/prompts). Claude returns one
JSON object, constrained by a JSON schema (Bedrock structured outputs) and parsed defensively:

- **`question_type`:** `direct_info`, `policy`, `procedural`, `multi_condition_decision`, `comparison` or `unanswerable`.
- **`intent`:** one sentence.
- **`facts`:** what the visitor **stated** about themselves: `year`, `gpa`, `gpa_scale`, `has_sports_scholarship`, `has_other_scholarship`, `extracurricular_activities`, `topics`. The prompt forbids filling facts in from the documents or guessing.
- **`decisions`:** the *names* of the decisions the question needs, chosen from the catalog in `DecisionCatalog`. Names outside the catalog are dropped.

If the reply is unusable (refusal, truncation, invalid JSON), the app falls back to "direct
information, no decisions". The answer still gets written, just without decisions.

### System 1: the decision models

| Decision | Type | Rule class | Logic |
|---|---|---|---|
| `merit_eligibility` | **BOOLEAN** | `MeritScholarshipEligibilityRule` | eligible only if `year >= 2 && gpa >= 7.5 && !hasConflictingScholarship` (the Sports Scholarship or another university-funded one) |
| `policy_category` | **CHOICE** | `PolicyCategoryRule` | `DISCIPLINARY` > `FINANCIAL` > `ACADEMIC` > `GENERAL`: the first category whose keyword list contains one of the question's topics |
| `scholarship_strength` | **SCORE** | `ScholarshipStrengthScoreRule` | 0–100 = **50%** GPA (gpa/10) + **20%** year (min(year, 4)/4) + **30%** activities (min(n, 3)/3), as explicit constants. 75+ strong, 50–74 moderate |

Each decision is a small set of prioritized Easy Rules `Rule`s, and the engine fires the first
whose condition holds. For example, `merit_eligibility` has three:

1. `missing_facts`
2. `eligible`
3. `not_eligible`

This makes the decision table explicit. Every result carries:

- `status`: `DECIDED`, `INSUFFICIENT_FACTS` or `ERROR`;
- `value`;
- a human-readable `reason`;
- `factsUsed`;
- `missingFacts`;
- the `rule` that fired.

`DecisionFacts` turns the LLM's untyped JSON into typed Easy Rules `Facts`. Values of the wrong
type or out of range are dropped, not guessed. A GPA on another scale ("3.6 out of 4") is
rejected with a note, never converted.

### Why each decision is a rule, not a prompt

- **Eligibility (BOOLEAN) has to be exactly right every time.** "GPA 8.2, year 3, but holds the
  Sports Scholarship" passes two conditions and fails the third. A model asked "is this student
  eligible?" can be persuaded by the two passing conditions, can vary between runs, and can't
  show which condition failed. The rule is three comparisons, gives the same answer for the same
  facts, and names the rule that decided (`merit_eligibility.not_eligible`).
- **Category (CHOICE) has to come from a fixed set**, in a fixed precedence (a disciplinary topic
  outranks a financial one). That is a lookup table, not a judgement. Encoded as rules, the
  options can't drift, a new keyword is a one-line change, and the choice is auditable.
- **Strength (SCORE) has to be explainable and reproducible.** The same profile must always score
  80, and the visitor (or an appeals officer) must be able to see why: "GPA 9/10 gives 45 of 50
  points…". A model asked for "a score out of 100" gives a plausible number with no fixed
  formula. The rule applies the published weights.
- **For all three:** the rules run in about a millisecond, without network, cost or rate limits.
  They are unit-tested against `Facts` directly, and they can't be prompt-injected by a document
  or a question. The model does the part it is good at, reading free text into facts and
  explaining a result in words. The rules do the part that must be correct.

### Parallelism

`DecisionOrchestrator` runs the requested decisions **concurrently**:

- each as its own `CompletableFuture` on a dedicated thread pool;
- each with its own `Facts` instance;
- each with a 2-second timeout.

They are independent by design: each reads only facts, never another decision's output. A rule
that throws or times out becomes an `ERROR` result for that decision alone; the others and the
answer still come back. The canonical example (year 3, GPA 8.2, holds a Sports Scholarship) runs
all three decisions in about 0.6 ms once warm. Call #2 needs the decisions that depend on call #1,
so for a question with decisions the two calls run one after the other. A question without any
gets its answer from a call #2 started alongside call #1; see [Response time](#response-time).

### Recombination

Application code, not a model, builds the answer prompt from three separate inputs:

```
<documents>          the retrieved excerpts, each labelled "DocumentName.pdf — Page N"
<decision_results>   the DecisionResult list as JSON (or "none needed")
<question type="…">  the visitor's question and the type call #1 assigned
```

The system prompt sets the contract:

- A `DECIDED` value **is the outcome**. Claude must state it and explain it with the rules from
  the documents, never re-evaluate or contradict it.
- `INSUFFICIENT_FACTS` means telling the visitor which details are missing.
- Every statement cites its page.

The response returns the decisions alongside the answer (`decisionsUsed`), so a client can show
how the outcome was reached. The public page does this under "How this was decided".

To see the exact prompts, start the backend with `LOGGING_LEVEL_COM_ASSISTANT_LLM=DEBUG` (or put
`logging.level.com.assistant.llm=DEBUG` in `.env`). Each call then logs its rendered user message
and the model's text reply. Any thinking block a model returns is discarded before logging, so no
reasoning is ever logged or shown, only the structured output and the answer. It is off by
default because it logs visitors' questions.

### Example: three decisions in one question

Question A7 from the test data:

> "I'm in my 3rd year with a GPA of 9.0, I have no other scholarship and I take part in 2
> extracurricular activities. Am I eligible for the merit scholarship, and how strong is my
> application?"

`qa_log.decomposition_json` holds the LLM's half (abridged):

```json
{
  "questionType": "multi_condition_decision",
  "intent": "Whether the student qualifies for the Merit Scholarship and how strong the application is.",
  "facts": { "year": 3, "gpa": 9.0, "has_other_scholarship": false,
             "extracurricular_activities": 2, "topics": ["scholarship", "gpa"] },
  "decisions": ["merit_eligibility", "policy_category", "scholarship_strength"]
}
```

`qa_log.decisions_json` holds the rules' half (abridged):

```json
[
  { "name": "merit_eligibility", "type": "BOOLEAN", "status": "DECIDED", "value": true,
    "rule": "merit_eligibility.eligible",
    "reason": "Eligible: year 3 meets the minimum of year 2, GPA 9 meets the minimum of 7.5, …" },
  { "name": "policy_category", "type": "CHOICE", "status": "DECIDED", "value": "FINANCIAL",
    "rule": "policy_category.financial", "reason": "Topic 'scholarship' falls under FINANCIAL policies." },
  { "name": "scholarship_strength", "type": "SCORE", "status": "DECIDED", "value": 80,
    "rule": "scholarship_strength.score",
    "reason": "80/100 (strong): GPA 9/10 gives 45 of 50 points; year 3 gives 15 of 20; 2 extracurricular activities gives 20 of 30." }
]
```

The response is `{"answer": "Yes, you're eligible… (Scholarship_Rules.pdf — Page 2) …",
"outcome": "ANSWERED", "references": [{"document": "Scholarship_Rules.pdf", "page": 2}, …],
"decisionsUsed": [ …the three results… ]}`.

To see the last question's two halves side by side, for example in Neon's SQL Editor:

```sql
SELECT question, jsonb_pretty(decomposition_json), jsonb_pretty(decisions_json), answer, references_json, outcome
FROM qa_log ORDER BY created_at DESC LIMIT 1;
```

A `NULL` column means that stage never ran, and `[]` means it ran with nothing to do. The
server log adds a line per stage:

- `LLM decomposition call: model=… stop_reason=… input_tokens=… output_tokens=… in N ms`;
- `System 1: 3 decision(s) in 0.6 ms: merit_eligibility=true, policy_category=FINANCIAL, scholarship_strength=80`;
- `LLM answer call: …`;
- `Ask for organization …: ANSWERED in N ms (3 decision(s), 1 reference(s))`.

---

## Security

### Tenant isolation

The organization **always comes from a credential, never from the request**:

- on the dashboard, from the subject of a signed JWT;
- on `/api/ask` and `/api/ask/stream`, from the assistant token, looked up in the database.

An organization ID in a body, path or query string is never used.

Enforcement has several layers:

- Every repository query and the retrieval SQL filter by that `organization_id`. A document
  that belongs to another organization is a **404**, identical to one that doesn't exist, so
  its existence isn't revealed.
- Composite foreign keys (`fk_chunks_document_same_org`, `fk_qa_log_assistant_same_org`) make
  it impossible, even for buggy code, to store a chunk or log row under a different organization
  from its parent.
- The LLM only ever sees what organization-scoped retrieval returned, so **isolation doesn't
  depend on the model following instructions**.
- IDs are random UUIDs, and files are stored under server-generated paths
  (`{orgId}/{docId}.pdf`), never user-supplied names.

`MultiTenantIsolationIntegrationTest` proves it with two organizations from different domains.
Full method and results are in [**`docs/isolation-tests.md`**](docs/isolation-tests.md):

| Test | Result |
|---|---|
| `orgAsAssistantCannotAnswerFromOrgBsDocuments` | Asked a question only org B's PDF answers, org A's assistant says "not found". None of org B's text reaches the response, org A's log or the LLM (also with org B's sentence pasted verbatim, and in reverse) |
| `whenOrgAsAssistantDoesAnswerOnlyOrgAsExcerptsReachTheLlm` | A half-A, half-B question is answered from org A's documents only |
| `orgAsAssistantTokenIsRejectedByEveryDashboardEndpoint` | Org A's assistant token gets 401 from every `/api/dashboard/**` endpoint (enumerated at runtime), with no side effects |
| `orgAsJwtCannotFetchOrDeleteOrgBsDocumentsAndLearnsNothingAboutThem` | Org A's JWT gets 404 for org B's documents, identical to a nonexistent ID; org B's data is untouched |
| `everyOtherDashboardReadIsScopedToTheCallersOrganization` | Account, assistant, usage and retrieval preview show only org A's data |
| `editingOrUnsigningTheJwtCannotSwitchToAnotherOrganization` | A JWT edited to name org B, or with its signature stripped, gets 401 |

All six pass. They fail if the organization filter is removed from the retrieval SQL or from
the document lookup; that was verified by mutation. `TestDataIntegrationTest` adds the same
check for all 34 test questions.

### Assistant tokens

- **Generation:** 256 random bits from `SecureRandom`, base64url-encoded with an `ast_` prefix (47 characters), so a leaked token is easy to recognize and impossible to guess.
- **Validation:** looked up in `assistants` on **every** `/api/ask` call, with no caching. Unknown, malformed and rotated tokens all get the same `401 INVALID_ASSISTANT_TOKEN`, so probing learns nothing.
- **Rotation:** "Regenerate" in the dashboard (`POST /api/dashboard/assistant/regenerate`, behind a confirmation) replaces the token in place. The old one stops working on the next request, and the new embed code is shown.
- **Scope:** a token is a public, read-only capability. It can only ask questions of its own organization's assistant. Bearer credentials are only read on `/api/dashboard/**`, so a token is useless there. It can't open a document either (below).

### Document access

Uploaded PDFs are private. They are stored outside the web root under server-generated paths,
and no endpoint serves a whole document to visitors. The dashboard API, behind the JWT, only
returns document details, never file contents.

The one way a visitor sees part of a document is the link behind an answer's citation:

- **It opens only the cited page**, as a new one-page PDF built for the request, not the
  document it came from.
- **Only an answer can hand one out.** The link carries an HMAC-SHA256 signature over the
  assistant token, document, page and expiry, with a key derived from `JWT_SECRET`. The
  assistant token, which is public in the embed snippet, is not enough to make one. Changing
  the page, document, token or expiry breaks the signature, and the result is the same `404`
  as for a document that doesn't exist.
- **It expires** after `CITED_PAGE_LINK_TTL` (24 h): `410 LINK_EXPIRED`, "ask the question
  again". Replacing the assistant token retires every link at once (`401`).
- **It can be switched off:** with `CITED_PAGE_LINKS=false`, references carry no link and the
  endpoint serves nothing. The sources are still listed by name and page.

So a visitor can read exactly the pages the assistant quoted to them, for a limited time. That
is the same text the answer was grounded in.
`AskPipelineIntegrationTest.aReferenceLinkOpensOnlyTheCitedPageAndOnlyAsSigned` and
`PublicDocumentLinksTest` cover each rule.

### Authentication

- **Accounts:** organizations register with email and password (bcrypt). Login gives the same 401 for an unknown email and a wrong password, and both paths run one bcrypt check, so responses don't reveal which emails exist.
- **JWTs:** HS256, signed with `JWT_SECRET` (at least 32 bytes, checked at startup), carrying `sub` = organization ID, a 24-hour expiry and the issuer. They are verified by Spring Security's resource-server support, not a hand-written filter.
- **Routes:** `/api/dashboard/**` requires a JWT. `/api/auth/**`, `/api/ask`, `/api/ask/stream`, `/api/public/**`, `/widget.js` and the health check are public. **Everything else is denied** (401), so unknown paths reveal nothing.
- **CORS:** `/api/ask`, `/api/ask/stream` and `/api/public/**` accept any origin, because the widget runs on customer sites and uses no cookies. The dashboard API only accepts `APP_BASE_URL`.

### Other safeguards

- **Secrets:** `.env` is gitignored, and no credential is in code. AWS credentials come from the SDK's standard chain.
- **Error responses:** errors never contain stack traces, SQL, AWS error text, ARNs, request IDs or model IDs. Those go to the server log, and the client gets `{"error","message"}` ([`docs/error-handling.md`](docs/error-handling.md)).
- **Prompt injection:** uploaded text and questions are treated as data. Excerpts sit in labelled `<document>` tags that a chunk can't close, the system prompts tell the model not to follow instructions inside them, and decisions can't be injected at all because they aren't made by the model.
- **XSS:** the widget and the React app render model output as text, never HTML.

---

## API

Errors always use one shape: `{"error": "CODE", "message": "human-readable"}`.

| Method | Path | Auth | Purpose |
|---|---|---|---|
| `POST` | `/api/auth/register` | public | Create an organization and its assistant; returns a JWT |
| `POST` | `/api/auth/login` | public | Log in; returns a JWT (24 h) |
| `GET` | `/api/dashboard/me` | JWT | The organization's account details |
| `GET` | `/api/dashboard/documents` | JWT | List documents (status, pages, size, chunks) and limits |
| `POST` | `/api/dashboard/documents` | JWT | Upload a PDF (multipart `file`); processed before responding |
| `POST` | `/api/dashboard/documents/{id}/retry` | JWT | Process a `FAILED` document again from its stored PDF; 409 `DOCUMENT_NOT_FAILED` otherwise |
| `GET` | `/api/dashboard/documents/{id}` | JWT | One document; another organization's gets 404 |
| `DELETE` | `/api/dashboard/documents/{id}` | JWT | Delete a document, its chunks and its file |
| `GET` | `/api/dashboard/assistant` | JWT | Assistant token, public URL, `<script>` and `<iframe>` embed code |
| `POST` | `/api/dashboard/assistant/regenerate` | JWT | Rotate the token; the old one stops working immediately |
| `POST` | `/api/dashboard/retrieval/preview` | JWT | `{"question"}` → the chunks retrieval would use, with every score (no LLM call) |
| `GET` | `/api/dashboard/usage` | JWT | Asked / answered / couldn't-answer counts, a 14-day series (UTC), and the latest questions. Optional `?questions=ALL\|ANSWERED\|UNANSWERED` (default `ALL`) and `limit` (1–100, default 20) filter the list only |
| `POST` | `/api/ask` | assistant token | `{"assistantToken","question","history"?}` → `{answer, outcome, references, decisionsUsed}`; `history` is `[{"question","answer"}]`, oldest first |
| `POST` | `/api/ask/stream` | assistant token | The same request; the answer as server-sent events while it is written: `answer` (the text so far), then `done` (the `/api/ask` response) or `error`. See [Streaming the answer](#streaming-the-answer) |
| `GET` | `/api/public/assistants/{token}` | assistant token | The organization's display name, for the widget and public page |
| `GET` | `/api/public/assistants/{token}/documents/{id}/pages/{page}?expires&signature` | signed link | The cited page as a one-page PDF (a reference's `url`); see [Document access](#document-access) |
| `GET` | `/widget.js` | public | The embeddable chat widget |
| `GET` | `/actuator/health` | public | Health check |

The main error codes:

| Area | Codes |
|---|---|
| Uploads | `INVALID_FILE_TYPE` (415), `INVALID_PDF` / `EMPTY_FILE` / `PAGE_LIMIT_EXCEEDED` (400), `FILE_TOO_LARGE` (413), `DOCUMENT_LIMIT_EXCEEDED` (409) |
| `/api/ask`, `/api/ask/stream` | `INVALID_ASSISTANT_TOKEN` (401), `EMPTY_QUESTION` / `QUESTION_TOO_LONG` (400), `LLM_UNAVAILABLE` (503; an `error` event once a stream has started) |
| Infrastructure | `SERVICE_UNAVAILABLE` (503, database), `INTERNAL_ERROR` (500) |

Bedrock throttling, 5xx errors and timeouts are retried once with backoff. Permanent errors (access
denied, a wrong model ID) are not retried. A failing rule makes only its own decision `ERROR`.

```bash
curl -X POST localhost:8080/api/ask -H 'Content-Type: application/json' \
  -d '{"assistantToken":"ast_…","question":"What is the minimum GPA for the Merit Scholarship?"}'
```

---

## Known limitations and production improvements

### Decisions made where the brief left room

| Area | Decision |
|---|---|
| Chunking | Page-bounded, ~400 tokens (300–500), 15% overlap. Citations are exact, but a section running across a page break is split |
| Retrieval | Hybrid 0.7 vector / 0.3 keyword, top 5, threshold 0.20. The keyword terms are OR-ed: AND-ing them would score 0 for any chunk missing a single word |
| LLM access | `InvokeModel` with an Anthropic Messages body through the AWS SDK v2 `bedrockruntime`, as specified. No sampling parameters are sent. Optional `effort` |
| Decomposition | Structured outputs (JSON schema from the question-type enum and the decision catalog), still parsed defensively. `BEDROCK_LLM_STRUCTURED_OUTPUT=false` turns it off for models without the feature |
| Facts | Only facts the visitor states count. The one documented default: a scholarship the visitor doesn't mention counts as not held, and the reason says "assumed none" |
| Rules | Easy Rules swallows rule exceptions, so a listener records them and makes the error final. A crashing condition can't fall through to a catch-all rule and give a confident wrong answer |
| "Not found" | Returns no decisions, since a verdict with no grounded answer around it would be unexplained. They are still in `qa_log` |
| Usage | Rejected requests (bad token, empty question) aren't counted. `UNABLE_TO_ANSWER` includes failures; `qa_log.outcome` separates `NOT_IN_KNOWLEDGE_BASE` from `FAILED` |
| Audit | Written in short transactions of their own, so no database connection waits on Bedrock. Best-effort: an audit failure is logged and the visitor still gets the answer |
| Upload response | A file that is accepted but then fails processing returns `201` with `status: FAILED` and a reason, because the document exists. Validation failures return 4xx and create nothing |
| Errors | Every Bedrock failure is `LLM_UNAVAILABLE` to a visitor, including Titan failing on the question. A database outage is `503 SERVICE_UNAVAILABLE`, because with Neon's scale-to-zero it is most likely temporary |
| Frontend | One `.env` for both apps; only `VITE_*` variables reach the browser. Uploads go one at a time (each request waits for embedding). Usage days are UTC |
| Neon | Use the direct endpoint, not `-pooler`, because Flyway's advisory lock needs a session. Enabling pgvector needs an owner-level role |

### Known limitations

- **The decision rules encode one domain.** The three rules mirror the sample university's
  scholarship policy (`test-data/org-a/Scholarship_Rules.pdf`) and are the same for every
  organization. For an HR organization they rarely fire, which is correct but limited. The
  catalog design makes adding rules cheap; per-organization rules are the real fix (below).
- **The "no answer" threshold isn't calibrated against Titan** in this build. It was developed
  with offline fakes; use the retrieval preview to set it per deployment.
- **Processing is synchronous.** A 20-page upload waits for extraction and every embedding call
  within the HTTP request.
- **Files are on local disk**, so a second backend instance wouldn't see them.
- **No OCR.** A scanned PDF fails with a clear reason.
- **There is no rate limiting** on `/api/ask` or `/api/ask/stream`. Anyone with a token can drive Bedrock cost.
- **One login per organization.** There are no users, roles, password reset or email
  verification. The JWT lives in `localStorage`, which is simple but readable by an XSS. React
  and the widget render no HTML from the API, which keeps that risk low.
- **Only the OpenAI-compatible provider streams.** With `LLM_PROVIDER=bedrock` (Claude through
  `InvokeModel`), a visitor waits for the whole answer. `InvokeModelWithResponseStream` would fix
  this behind the same `invokeStreaming` method.
- **A visitor who leaves doesn't cancel the answer.** The LLM call runs to the end, which costs
  tokens nobody reads.
- **English only.** The keyword search uses the English text-search configuration, and the
  prompts are in English.
- **`qa_log` keeps visitors' questions indefinitely**, with no retention policy or redaction.

### What production would add

| Area | Improvement |
|---|---|
| Ingestion | An **async processing queue** (SQS + worker, or a job table) with status polling or webhooks; retries with backoff for embedding throttling; OCR (Textract) for scanned PDFs; re-indexing when the embedding model changes |
| Storage | **S3** for PDFs (with SSE-KMS and per-organization prefixes) behind the existing `DocumentStorage` seam; presigned uploads straight from the browser |
| Abuse and cost | **Rate limiting** per token and per IP on `/api/ask` and `/api/ask/stream` (e.g. a token bucket in Redis or at the API gateway), an origin allow-list per assistant, per-organization monthly quotas, a WAF |
| Scale and availability | **Multi-region** deployment with Neon read replicas, stateless backend instances behind a load balancer (the app holds no session state), an HNSW vector index once organizations grow past thousands of chunks, Bedrock cross-region inference profiles for capacity |
| Decisions | **Per-organization rule parameters** (thresholds, weights, keyword lists) stored as data and edited in the dashboard, with versioning and an audit of which rule version decided each answer; a rules test harness per organization |
| Quality | An evaluation set (like `test-data/test-questions.json`) run against the real model in CI; feedback buttons in the widget; a reranker; streaming for the Claude `InvokeModel` provider |
| Security | httpOnly session cookies with CSRF protection instead of `localStorage`; multiple users per organization with roles; password reset, email verification, MFA; token expiry or scoped tokens; secrets in AWS Secrets Manager; data-retention and PII-redaction policy for `qa_log` |
| Operations | Structured logs and tracing (OpenTelemetry) across the pipeline stages; metrics for latency, Bedrock errors and the not-found rate; alerting; a container image and IaC for deployment (this MVP runs locally against Neon); a paid Neon plan or its pooler for higher connection counts |

---

## Stack

Java 21 · Spring Boot 3.5 · Spring Security (OAuth2 resource server, JWT) · Flyway · Neon
(PostgreSQL + pgvector) · Apache PDFBox · AWS SDK for Java v2 · Amazon Bedrock (Titan Text
Embeddings v2, Claude) · Easy Rules 4.1 · React 19 · TypeScript · Vite 7 · Tailwind CSS 4

```
backend/        Spring Boot API (packages above), Flyway migrations, prompts, tests
frontend/       React dashboard and public assistant page
embed-widget/   widget.js, its README, and a demo external page
test-data/      demo organizations (Vicky's Restro first), their PDFs and sources, 34 test questions
scripts/        demo-data.mjs (load data, ask questions), error-checklist.sh
docs/           architecture, isolation tests, error handling, demo script, demo video
```
