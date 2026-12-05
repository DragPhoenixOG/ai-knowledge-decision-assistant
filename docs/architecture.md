# Architecture

This page is the reference for the system's shape. It covers the components, how a request
travels through them, where the data lives, and where the line between the language model and
the rule engine runs. The root [README](../README.md) summarizes it, and the
[demo script](demo-script.md) walks through it on screen. For classes, methods, constants and wire formats, see the
[low-level design](architect.md).

## The system at a glance

```mermaid
flowchart LR
    subgraph Browsers
        DASH["Dashboard<br/>React + Vite<br/>:5173"]
        PAGE["Public assistant page<br/>/assistant/{token}"]
        WIDGET["widget.js<br/>on a customer's site"]
    end

    subgraph Backend["Spring Boot backend :8080"]
        SEC["Spring Security<br/>JWT on /api/dashboard/**"]
        AUTHC["auth/<br/>register, login, JWT"]
        DASHC["dashboard/<br/>documents, assistant,<br/>usage, retrieval preview"]
        TENANT["tenant/<br/>assistant tokens"]
        KB["knowledgebase/<br/>PDFBox, chunker,<br/>embeddings, hybrid search"]
        PIPE["pipeline/<br/>AskPipelineService"]
        LLM["llm/<br/>LlmClient →<br/>BedrockLlmClient"]
        DEC["decision/<br/>System 1: Easy Rules<br/>DecisionOrchestrator"]
        ERR["common/<br/>GlobalExceptionHandler"]
    end

    subgraph Neon["Neon: PostgreSQL + pgvector"]
        DB[("organizations · assistants<br/>documents · chunks (vector 1024)<br/>usage_events · qa_log")]
    end

    DISK[("Local disk<br/>storage/{orgId}/{docId}.pdf")]

    subgraph Bedrock["Amazon Bedrock"]
        TITAN["Titan Text<br/>Embeddings v2"]
        CLAUDE["Claude<br/>(model ID from env)"]
    end

    DASH -- "JWT" --> SEC
    SEC --> AUTHC
    SEC --> DASHC
    PAGE -- "assistant token" --> PIPE
    WIDGET -- "assistant token" --> PIPE
    DASHC --> KB
    DASHC --> TENANT
    PIPE --> TENANT
    PIPE --> KB
    PIPE --> LLM
    PIPE --> DEC
    KB --> TITAN
    KB --> DISK
    LLM --> CLAUDE
    AUTHC --> DB
    TENANT --> DB
    KB --> DB
    PIPE --> DB
```

There are three runtime pieces:

- **The frontend** (`frontend/`, port 5173) holds the organization dashboard and the public chat page.
- **The backend** (`backend/`, port 8080) is a single Spring Boot app that holds all the logic.
- **The embeddable widget** (`embed-widget/widget.js`) is served by the backend at `/widget.js`.

The backend talks to two managed services:

- **Neon**, which holds every table and the chunk vectors.
- **Amazon Bedrock**, which runs the embeddings and the language model.

Uploaded PDFs are kept on local disk. There is no other infrastructure: no Docker, no local
database, no queue, no cache.

## Components

Each backend package has one job. Data only crosses tenant lines where a package names the
organization explicitly.

| Package | Main classes | Responsibility |
|---|---|---|
| `config/` | `SecurityConfig`, `JwtConfig`, `BedrockConfig`, `AppProperties` | Route protection: JWT on `/api/dashboard/**`, everything else denied unless listed as public. CORS. The Bedrock clients with their retry and timeout policy. Typed settings from `.env` |
| `auth/` | `AuthController`, `AuthService`, `JwtService` | Register and log in (bcrypt). Issue HS256 JWTs whose `sub` is the organization ID. Turn a verified JWT into an `OrgPrincipal` |
| `tenant/` | `AssistantService`, `AssistantTokenGenerator`, `PublicAssistantController` | One assistant per organization. Generate and rotate the `ast_…` token. Resolve token → organization on every public request. Build the public URL and embed snippets |
| `dashboard/` | `DocumentController`, `AssistantController`, `UsageController`, `RetrievalPreviewController`, `AccountController` | The organization's own API. Every handler takes the organization from the `OrgPrincipal`, never from the request |
| `knowledgebase/` | `KnowledgeBaseService`, `DocumentIngestionService`, `PdfTextExtractor`, `TextChunker`, `BedrockEmbeddingClient`, `RetrievalService`, `LocalDocumentStorage`, `StaleProcessingSweeper` | Upload validation and limits. Per-page text extraction. Page-bounded chunking. Titan embeddings. Hybrid vector + keyword search restricted to one organization. Failing documents stuck in processing |
| `llm/` | `LlmClient`, `BedrockLlmClient`, `PromptTemplates`, `DecompositionSchema`, `DecompositionParser` | The only code that talks to Claude: LLM call #1 (understand) and LLM call #2 (answer). Prompts live as text files in `resources/prompts/` |
| `decision/` | `DecisionCatalog`, `DecisionFacts`, `DecisionOrchestrator`, `MeritScholarshipEligibilityRule`, `PolicyCategoryRule`, `ScholarshipStrengthScoreRule` | System 1: typed facts and deterministic Easy Rules decisions, run in parallel. No model calls |
| `pipeline/` | `AskController`, `AskPipelineService`, `Citations`, `LiveAnswer`, `AskAuditService` | `/api/ask` and `/api/ask/stream`: orchestrates the stages, combines their outputs, builds references, streams the answer as it is written, writes `qa_log` and `usage_events` |
| `common/` | `GlobalExceptionHandler`, `ApiError`, `ApiException` | One JSON error shape, `{"error","message"}`, for every failure. Internals are logged, never returned |

In the **frontend** (React 19 + TypeScript + Tailwind):

- `pages/` has the login and registration pages, the knowledge base, the assistant (link and embed code), usage, and the public chat page (`PublicAssistantPage`).
- `api/client.ts` is the only place that calls the backend.
- `auth/` keeps the JWT and logs out on any 401.

The **widget** is a single dependency-free script. It renders a floating chat button inside a
Shadow DOM, reads the token from its own `data-assistant-token` attribute, and calls
`/api/public/assistants/{token}` and `/api/ask/stream` on the origin it was loaded from. It inserts
answers as text, never as HTML.

## Request flows

### 1. A visitor asks a question: `POST /api/ask` or `/api/ask/stream`

This is the flow the brief is about. The language model works on either side of the rule
engine, never inside it.

```mermaid
sequenceDiagram
    autonumber
    participant V as Visitor (widget / page)
    participant P as AskPipelineService
    participant T as AssistantService
    participant R as RetrievalService
    participant E as Titan (Bedrock)
    participant L as BedrockLlmClient
    participant C as Claude (Bedrock)
    participant D as DecisionOrchestrator
    participant A as AskAuditService
    V->>P: {assistantToken, question}
    P->>T: resolve token (DB lookup, every call)
    T-->>P: organizationId (or 401)
    P->>P: validate question (400 if empty / too long)
    P->>R: search(organizationId, question)
    R->>E: embed question
    R->>R: hybrid SQL over this org's READY chunks
    R-->>P: top 5 chunks + "relevant?" (score ≥ 0.20)
    alt nothing relevant
        P->>A: log NOT_IN_KNOWLEDGE_BASE
        P-->>V: "I couldn't find the answer…" (no LLM call)
    else relevant chunks
        par answer started early, with no decisions
            P->>L: generateAnswer(question, [], chunks)
            L->>C: LLM call #2: excerpts + question
        and
            P->>L: understand(question, chunks)
            L->>C: LLM call #1 (JSON schema)
            C-->>L: {question_type, intent, facts, decisions}
            L-->>P: Decomposition
        end
        P->>D: run(decomposition)
        par one thread per requested decision
            D->>D: merit_eligibility (BOOLEAN)
        and
            D->>D: policy_category (CHOICE)
        and
            D->>D: scholarship_strength (SCORE)
        end
        D-->>P: List<DecisionResult> (≈1 ms, no network)
        alt no decisions
            C-->>L: cited answer, or NOT_IN_KNOWLEDGE_BASE
            P-->>V: stream only: "answer" events, the early answer so far
            L-->>P: the early answer
        else decisions
            P->>L: cancel the early answer (never shown)
            P->>L: generateAnswer(question, decisions, chunks)
            L->>C: LLM call #2: excerpts + decision results + question
            C-->>L: cited answer, or NOT_IN_KNOWLEDGE_BASE
            P-->>V: stream only: "answer" events, the answer so far
            L-->>P: answer
        end
        P->>P: references = retrieved pages the answer cites
        P->>A: qa_log row (decomposition_json, decisions_json, answer, references) + usage_events
        P-->>V: {answer, outcome, references, decisionsUsed} (stream: the "done" event)
    end
```

Step by step:

1. **Identify the organization.** The assistant token is looked up in `assistants` on every
   call, without caching, so a rotated token stops working immediately. Unknown, malformed and
   rotated tokens all get the same 401.
2. **Validate the question.** Empty → 400 `EMPTY_QUESTION`; over 1,000 characters →
   400 `QUESTION_TOO_LONG`. Rejected requests aren't counted as questions.
3. **Retrieve.** Titan embeds the question. One SQL statement then scores that organization's
   chunks, combining vector similarity with Postgres full-text rank (0.7/0.3), and returns the
   top 5. If the best score is below 0.20, the visitor is told the documents don't cover the
   question, and no model is called. A follow-up question (one sent with `history`, the last
   3 turns of the chat) is also searched together with the visitor's last two questions, and each
   chunk keeps its better score, so "What do they do?" finds the page the earlier question was about.
   Both LLM calls also see those turns, for working out what "they" refers to, never as a source.
4. **LLM call #1, understand.** Claude receives the question, the excerpts (only so it can tell
   what the documents cover) and the decision catalog. It returns JSON constrained by a schema:
   - the question type;
   - a one-line intent;
   - the facts the visitor stated (year, GPA, scholarships, activities, topics);
   - the names of the decisions the question needs.

   It never computes a decision.
5. **System 1, decide.** `DecisionFacts` converts the JSON facts into typed Easy Rules `Facts`,
   dropping wrong types or ranges. The orchestrator runs each requested decision on its own
   thread with its own `Facts`, with a 2-second timeout per rule. Each result records its status,
   value, reason, the facts it read and the rule that fired.
6. **Combine.** Application code places the retrieved excerpts (labelled
   `DocumentName.pdf — Page N`) and the decision results (as JSON) into separate tagged blocks of
   the answer prompt. The system prompt tells Claude that a `DECIDED` value is the outcome, to be
   explained rather than re-evaluated.
7. **LLM call #2, answer.** It is started at step 4, alongside call #1, with no decisions. If
   call #1 asked for none, that answer is used as is; its prompt is the same either way. If it
   asked for decisions, the early call is cancelled and a new one gets the results. So most
   questions wait for the longer of the two calls instead of both (`ASK_PARALLEL_ANSWER`).
   Claude writes a short answer (paragraphs, `- ` bullets, `**bold**`
   key facts) that cites its sources. If the excerpts don't contain the answer, it replies
   exactly `NOT_IN_KNOWLEDGE_BASE`; a partial answer followed by that marker keeps the answer.
   On `/api/ask/stream`, the answer that will be used is sent as it is written (`LiveAnswer`):
   the whole text so far in each `answer` event, citations already numbered, never the marker
   and never a half-written citation. The early answer stays hidden until call #1 asks for no
   decision, so a cancelled one is never seen.
8. **References.** The response lists the retrieved pages the answer actually cites, numbered.
   Each citation in the text becomes a marker such as `[1]`, and each reference has a link that
   opens that page alone, as a one-page PDF, through a signed link that expires. A citation the
   model invents never becomes a reference.
9. **Audit and respond.** The `qa_log` row stores the two halves separately:
   - `decomposition_json` is what the LLM produced;
   - `decisions_json` is what the rules produced.

   `usage_events` gets `QUESTION_ASKED` plus `ANSWERED` or `UNABLE_TO_ANSWER`.

If any stage fails:

- the visitor gets a clean JSON error (for example `503 LLM_UNAVAILABLE`), or on
  `/api/ask/stream`, once the answer has started, an `error` event with the same body;
- the `qa_log` row is still written, with outcome `FAILED`;
- a single failing rule only turns that one decision into `ERROR`.

### 2. An organization uploads a PDF: `POST /api/dashboard/documents`

```mermaid
sequenceDiagram
    autonumber
    participant U as Dashboard
    participant I as DocumentIngestionService
    participant S as LocalDocumentStorage
    participant X as PdfTextExtractor (PDFBox)
    participant H as TextChunker
    participant E as Titan (Bedrock)
    participant DB as Neon
    U->>I: multipart file + JWT (org from token)
    I->>I: under 10 documents, ≤ 10 MB, %PDF- header, opens, 1–20 pages
    I->>DB: lock org row, re-check the limit, insert PROCESSING
    I->>S: save storage/{orgId}/{docId}.pdf
    I->>X: text per page
    X-->>I: [page 1 text, page 2 text, …]
    I->>H: chunk each page separately
    H-->>I: chunks (~400 tokens, 15% overlap, page number kept)
    I->>E: embed chunks (4 concurrent)
    E-->>I: 1024-dim vectors
    I->>DB: insert chunks, mark READY
    I-->>U: 201 {status: READY, pageCount, chunkCount}
    Note over I,DB: Any failure after the insert → FAILED with a reason.<br/>A sweeper fails anything still PROCESSING after 15 min.<br/>Retry re-processes a FAILED document from its stored PDF.
```

Processing is synchronous (the request returns when the document is READY or FAILED), and
database transactions never stay open while waiting for Bedrock.

### 3. Dashboard requests

The browser sends `Authorization: Bearer <JWT>`. Spring Security verifies the signature and
expiry, then turns the `sub` claim into an `OrgPrincipal`. Every dashboard handler reads the
organization from that principal, and every repository call filters by it.

An assistant token is not a JWT, and it gets 401 on every dashboard route. Unknown paths are
denied as well.

## Data model

```mermaid
erDiagram
    organizations ||--|| assistants : "has one"
    organizations ||--o{ documents : owns
    documents ||--o{ chunks : "split into"
    organizations ||--o{ usage_events : counts
    assistants ||--o{ qa_log : answers
    organizations {
        uuid id PK
        text name
        text email UK
        text password_hash
    }
    assistants {
        uuid id PK
        uuid organization_id FK, UK
        text token UK
        timestamptz regenerated_at
    }
    documents {
        uuid id PK
        uuid organization_id FK
        text filename
        int page_count
        text status
        text error_message
    }
    chunks {
        uuid id PK
        uuid document_id FK
        uuid organization_id FK
        int page_number
        text chunk_text
        vector embedding
        tsvector text_search
    }
    qa_log {
        uuid id PK
        uuid organization_id FK
        uuid assistant_id FK
        text question
        jsonb decomposition_json
        jsonb decisions_json
        text answer
        jsonb references_json
        text outcome
    }
    usage_events {
        uuid id PK
        uuid organization_id FK
        text event_type
    }
```

Every tenant-owned row carries `organization_id`. Two composite foreign keys go further: they
make it impossible, even for buggy application code, to file a row under a different
organization from its parent.

- `fk_chunks_document_same_org`: `chunks(document_id, organization_id)` → `documents(id, organization_id)`.
- `fk_qa_log_assistant_same_org`: `qa_log(assistant_id, organization_id)` → `assistants(id, organization_id)`.

All primary keys are random UUIDs, so IDs in URLs can't be guessed. Flyway owns the schema
(`V1__baseline_schema.sql`, `V2__qa_log_outcome.sql`). It also enables `pgvector` and creates
the generated `tsvector` column used for keyword search.

## The LLM / System 1 boundary

| | LLM (Claude on Bedrock) | System 1 (Easy Rules, plain Java) |
|---|---|---|
| Calls per question | 2 (understand, answer), or 0 when retrieval finds nothing | 0–3 decisions, in parallel |
| Input | Question, excerpts, decision results | Typed facts the visitor stated |
| Output | Question type, facts, decision *names*; the final wording | Decision *values*: BOOLEAN, CHOICE, SCORE, with the rule that fired |
| Deterministic | No | Yes: same facts, same result |
| Latency | Seconds (network) | About 1 ms, in-process |
| Where | `llm/` | `decision/` |
| Logged as | `qa_log.decomposition_json`, answer | `qa_log.decisions_json` |

They meet in exactly one place, `AskPipelineService`. It hands the decomposition to the
orchestrator, then hands the orchestrator's results to the answer call. Nothing else passes
between the two packages. `DecisionCatalog`, the list of decisions that exist, is the one piece
both sides read. The prompt shows the catalog to the model so it can *request* decisions, and
the orchestrator maps each name to its rules. The README explains why each decision is a rule
rather than a prompt.

## Deployment (development)

| Piece | Runs with | Address |
|---|---|---|
| Backend | `./mvnw spring-boot:run` in `backend/` | http://localhost:8080 |
| Frontend | `npm run dev` in `frontend/` | http://localhost:5173 |
| Database | Neon (remote, serverless; suspends after ~5 min idle) | `DATABASE_URL` |
| AI | Amazon Bedrock in `AWS_REGION` | AWS SDK default credentials chain |
| Files | Local disk | `STORAGE_ROOT` (default `backend/storage`) |

The README's "Known limitations and production improvements" lists what a production deployment
would change: an async ingestion queue, S3, rate limiting, multi-region, per-organization rule
parameters, and more.
