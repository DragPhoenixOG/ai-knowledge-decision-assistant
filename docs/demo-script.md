# Demo video script

This is a timed outline for a **13–14 minute** recording (the brief asks for 8–15). It covers
the four sections the assignment requires, in order:

| # | Section | Time |
|---|---|---|
| 1 | Product walkthrough | 0:45 – 4:45 |
| 2 | Architecture | 4:45 – 7:15 |
| 3 | AI decision flow | 7:15 – 11:15 |
| 4 | Multi-tenant isolation | 11:15 – 13:15 |

They are framed by a short intro (0:00–0:45) and a wrap-up (13:15–13:45).

Each step says which **screen** to show, what to **do**, what to **point at**, and what to
**say**. Spoken lines are suggestions; say them in your own words.

All questions come from [`test-data/test-questions.md`](../test-data/test-questions.md), so you
can check expected answers in advance.

> **No chain-of-thought.** The assignment says not to expose raw model reasoning, and nothing
> in this demo does. The app never requests or stores reasoning, and it discards any thinking
> block a model returns before logging. What you show is the model's *structured output*
> (the decomposition JSON), the *rule results* and the *final answer*. If you use a model with
> extended thinking, the DEBUG lines below still show only the text output.

---

## Before recording

Allow about 20 minutes for this setup.

### 1. Start the backend

Use real Neon and Bedrock (not the offline fakes), with the LLM prompt log turned on:

```bash
cd backend
LOGGING_LEVEL_COM_ASSISTANT_LLM=DEBUG LOGGING_LEVEL_COM_ASSISTANT_KNOWLEDGEBASE=DEBUG ./mvnw spring-boot:run
```

These two loggers add the lines used in section 3:

| Log line | Logger |
|---|---|
| `Retrieval for org …: 5 candidates, top score …, relevant=true` | knowledge base |
| `LLM decomposition prompt` and `LLM decomposition reply` | LLM |
| `LLM answer prompt` and `LLM answer reply` | LLM |

The `System 1: … decision(s) in … ms` and `Ask for organization …` lines are INFO and always
on. You can also turn the loggers on in `.env`, as `logging.level.com.assistant.llm=DEBUG`.

Use a large terminal font, and clear the terminal just before section 3.

### 2. Start the frontend

```bash
cd frontend
npm run dev
```

### 3. Preload Globex, and rehearse

Preload Globex Corporation, the second organization, from the repository root. Acme University
is created on camera.

```bash
node scripts/demo-data.mjs setup globex
```

Rehearse the questions against the real model once, and check that the answers read well:

```bash
node scripts/demo-data.mjs setup acme
```

```bash
node scripts/demo-data.mjs ask A1 A4 A7 A8 A11 B3 B7
```

This rehearsal Acme uses the script's email. **On camera, register Acme with a different email**
(say `admissions@acme-university.test`), so the live account starts empty.

### 4. Warm everything up

Ask Globex's assistant one question just before recording. This wakes Neon (the first request
after ~5 minutes idle takes a few seconds) and makes the first Bedrock call.

### 5. Prepare the browser

| Window or tab | What it holds |
|---|---|
| Main window | `http://localhost:5173/register` |
| A **private / incognito window** | Globex's dashboard: `people@globex-corp.test` / `globex-demo-2026` |
| A tab | [`docs/architecture.md`](architecture.md) on GitHub (it renders the Mermaid diagrams), or a Markdown preview in your editor |
| A tab | Neon console → your project → **SQL Editor**, with the query from section 3, step 3.3, pasted in |
| File manager | Open on `test-data/org-a/` |
| PDF viewer | `test-data/org-a/Scholarship_Rules.pdf`, open at page 2 |

### 6. Prepare the external page and the test run

- **Demo page server:** from the repository root, run `python3 -m http.server 5500 --directory embed-widget`. The page's snippet gets replaced on camera.
- **Isolation tests:** run them once and keep the output in a terminal tab for section 4:

  ```bash
  cd backend
  ./mvnw test -Dtest=MultiTenantIsolationIntegrationTest
  ```

---

## Intro (0:00 – 0:45)

- **Screen:** the README on GitHub, scrolled to the top.
- **Say:**
  - "This is a multi-tenant knowledge assistant. An organization uploads its PDFs and gets a chat assistant it can embed on its website. The assistant answers only from that organization's documents, and cites the page."
  - "Every answer uses two different kinds of AI. A language model, Claude on Amazon Bedrock, understands the question and writes the answer. Deterministic rules, System 1 decision models built on Easy Rules, make the actual decisions: eligibility, categories and scores. You'll see exactly where one stops and the other starts."
  - "I'll show the product, the architecture, one question traced through the whole pipeline, and tenant isolation."

---

## 1. Product walkthrough (0:45 – 4:45)

### 1.1 Register and log in (0:45 – 1:15)

- **Screen:** `/register`, the "Create your organization" page.
- **Do:**
  1. Type organization name **Acme University**, email `admissions@acme-university.test`, and a password.
  2. Click **Create account**.
- **Point at:**
  - you land on **Knowledge base**, empty ("Your knowledge base is empty");
  - the sidebar holds Knowledge base, Assistant and Usage;
  - the organization name sits bottom-left.
- **Say:** "Registering creates the organization and its assistant, and logs me in. The session is a signed token that carries the organization's ID; the server never takes an organization ID from the browser."

### 1.2 Upload and manage PDFs (1:15 – 2:30)

- **Screen:** Knowledge base.
- **Do:**
  1. Drag the three PDFs from `test-data/org-a/` onto the drop zone: Scholarship_Rules (5 pages), Attendance_Policy (3), Academic_Calendar (2).
  2. While they upload, drag `test-data/org-a/README.md` onto the drop zone as well.
- **Point at:**
  - each file's progress bar, then "Processing: reading pages and indexing text…";
  - each row then turns **Ready** with its page count and size;
  - the **3/10 documents** limit indicator;
  - the README is refused before upload with "Only PDF files can be uploaded."
- **Say:**
  - "Each upload is validated: PDF only, 10 MB, 20 pages, 10 documents."
  - "Each PDF is then read page by page, cut into chunks of about 400 tokens that never cross a page, embedded with Titan, and stored in Postgres with pgvector on Neon."
  - "Every chunk remembers its page, which is how answers can cite 'page 2'."
- **Do:**
  1. Click **Delete** on Academic_Calendar.pdf and confirm in the dialog.
  2. Drag it back in.
- **Say:** "Deleting removes the file, its chunks and its embeddings."

### 1.3 Assistant URL and embed code (2:30 – 3:00)

- **Screen:** Assistant.
- **Point at:**
  - **Public link** (`…/assistant/ast_…`) with **Copy link** and **Open**;
  - **Add to your website** with **Chat widget** and **Inline (iframe)**;
  - the `<script src="…/widget.js" data-assistant-token="ast_…">` snippet;
  - **Regenerate link**.
- **Do:** click **Copy code** on the Chat widget snippet.
- **Say:** "The token is 256 random bits. It is checked against the database on every question, and it can't open the dashboard. We'll rotate it later."

### 1.4 Embed it in an external site (3:00 – 3:45)

- **Screen:** your editor with `embed-widget/demo-external-page.html`.
- **Do:**
  1. Replace the placeholder `<script … PASTE_YOUR_ASSISTANT_TOKEN_HERE …>` line near the bottom with the copied snippet, and save.
  2. Open `http://localhost:5500/demo-external-page.html`, the fictional Acme University homepage.
- **Point at:** the chat button in the bottom-right corner.
- **Do:**
  1. Open it.
  2. Ask **A1**: *"What is the minimum GPA for the Merit Scholarship?"*
- **Point at:**
  - the answer (7.5 on the 10-point scale);
  - the citation **[1]** and the source **Scholarship Rules · p. 2**.
- **Do:** click **[1]**: the cited page opens on its own (only that page, through a signed link).
- **Point at:** *"The student's cumulative GPA is 7.5 or higher on the 10-point scale."*
- **Say:** "The widget is one script, rendered in a Shadow DOM so the host page can't break it. The answer cites a page, and that page really says it."

### 1.5 More question types on the public page (3:45 – 4:20)

- **Screen:** Assistant → **Open**, the standalone public page.
- **Do:** ask **A4**, *"How do I apply for a leave of absence?"*.
- **Point at:** numbered steps and the 4-week deadline, cited to Attendance_Policy.pdf — Page 3.
- **Optional:** ask **A10**, *"What's the difference between the sports scholarship and merit scholarship requirements?"*. It is a comparison, citing page 3's table.
- **Say:** "Procedural and comparison questions need no decision rules, so they go straight from retrieval to the answer."

### 1.6 Usage (4:20 – 4:45)

- **Screen:** Usage.
- **Point at:**
  - **Questions asked**, **Answered** and **Couldn't answer**;
  - **Questions per day**;
  - **Recent questions** (click **Show answer** on one).
- **Say:** "Organizations see what visitors asked, and especially what couldn't be answered. That tells them which document to upload next."

---

## 2. Architecture (4:45 – 7:15)

### 2.1 Components (4:45 – 5:45)

- **Screen:** `docs/architecture.md`, the first diagram, "The system at a glance".
- **Do:** walk the diagram left to right, naming each box.
- **Say:**
  - "Browsers on the left: the React dashboard, the public assistant page, and the widget on a customer's site. The dashboard authenticates with a JWT; the page and the widget only carry the assistant token."
  - "In the middle, one Spring Boot backend, organized by responsibility:
    - `auth` for accounts and JWTs;
    - `tenant` for assistant tokens;
    - `dashboard` for the organization's own API;
    - `knowledgebase` for PDFBox extraction, chunking, Titan embeddings and hybrid search;
    - `llm`, the only code that talks to Claude;
    - `decision`, the System 1 rule engine;
    - `pipeline`, which orchestrates a question."
  - "On the right: Neon (Postgres plus pgvector) for all data including vectors, local disk for the PDFs, and Bedrock for Titan and Claude. No Docker and no local database; Neon is remote and serverless."

### 2.2 The request flow (5:45 – 6:45)

- **Screen:** the second diagram, "A visitor asks a question" (sequence).
- **Do:** trace it top to bottom.
- **Say:** "A question goes through nine steps:
  1. The token resolves to an organization.
  2. The question is validated.
  3. **Retrieval** embeds the question and runs one SQL query mixing vector similarity (70%) and keyword relevance (30%) over *this organization's* chunks only. If nothing scores above 0.20, the visitor is told it isn't in the documents, and no model is called.
  4. **LLM call 1** reads the question and returns JSON: the question type, the facts the visitor stated, and which decisions are needed. It *names* decisions; it never makes them.
  5. **System 1** runs those decisions as Easy Rules, in parallel, in about a millisecond.
  6. Application code **combines** the excerpts and the decision results.
  7. **LLM call 2** writes the answer with citations.
  8. References are built from the pages actually cited.
  9. Everything is logged."

### 2.3 Data and tenancy (6:45 – 7:15)

- **Screen:** the data-model diagram.
- **Point at:**
  - `organization_id` on every table;
  - the composite keys from `chunks` to `documents` and from `qa_log` to `assistants`;
  - the `decomposition_json` and `decisions_json` columns.
- **Say:** "Every row belongs to an organization, and the database itself refuses a chunk filed under another organization's document. `qa_log` stores the LLM's half and the rules' half of every answer in separate columns, which is what we'll look at next."

---

## 3. AI decision flow (7:15 – 11:15)

The question is **A7**, which needs all three decision types:

> I'm in my 3rd year with a GPA of 9.0, I have no other scholarship and I take part in 2
> extracurricular activities. Am I eligible for the merit scholarship, and how strong is my
> application?

### 3.1 Ask it (7:15 – 7:45)

- **Screen:** the Acme public assistant page, with browser DevTools open on **Network**.
- **Do:** clear the backend terminal, then ask A7.
- **Point at:**
  - the answer: eligible, with a strong application, 80/100;
  - the citations and the sources **Scholarship Rules · p. 2** (and possibly p. 4);
  - **How this was decided · 3 rule checks**: expand it to show **Merit scholarship eligibility: Eligible**, **Policy category: Financial** and **Scholarship application strength: 80 / 100**, each with its reason.
- **Say:** "The answer is in plain language, but the three verdicts under it weren't written by the model. Let's see where each part came from."

### 3.2 Retrieval and LLM call 1: decomposition (7:45 – 8:45)

- **Screen:** the backend terminal, scrolled to the top of this request.
- **Point at:**
  - `Retrieval for org …: 5 candidates, top score 0.6…, relevant=true`, which means the threshold passed;
  - `LLM decomposition prompt, user message:`, showing `<documents>` with `source="Scholarship_Rules.pdf — Page 2"` labels and then `<question>`;
  - `LLM decomposition reply:`, the JSON, roughly:

    ```json
    {"question_type": "multi_condition_decision",
     "intent": "…eligible for the Merit Scholarship and how strong the application is",
     "facts": {"year": 3, "gpa": 9.0, "gpa_scale": null, "has_sports_scholarship": null,
               "has_other_scholarship": false, "extracurricular_activities": 2,
               "topics": ["scholarship", "gpa"]},
     "decisions": ["merit_eligibility", "policy_category", "scholarship_strength"]}
    ```

  - `LLM decomposition call: model=… input_tokens=… output_tokens=… in … ms`.
- **Say:**
  - "This is LLM call 1, decomposition. Claude classified the question, pulled out *only the facts the student stated* (year 3, GPA 9.0, no other scholarship, two activities), and named three decisions from a fixed catalog."
  - "The output is constrained by a JSON schema, and it is a structured result, not the model's reasoning. Notice it contains no verdict: it doesn't say 'eligible', and it doesn't say '80'."

### 3.3 System 1: the parallel Easy Rules decisions (8:45 – 9:45)

- **Screen:** the terminal.
- **Point at:**

  ```
  System 1: 3 decision(s) in 0.7 ms: merit_eligibility=true, policy_category=FINANCIAL, scholarship_strength=80
  ```

- **Say:** "Three decisions in under a millisecond, with no network call. That's because no model was involved."
- **Screen:** `backend/src/main/java/com/assistant/decision/DecisionOrchestrator.java`, the `run` method.
- **Point at:** `CompletableFuture.supplyAsync(() -> evaluate(decision, facts), executor)`, with one future per decision, a 2-second timeout, and failures isolated.
- **Say:** "Each decision runs on its own thread with its own facts. They're independent, so they run in parallel, and if one rule fails only that decision becomes an error."
- **Screen:** `MeritScholarshipEligibilityRule.java`.
- **Point at:** the `merit_eligibility.eligible` rule's condition, `year(facts) >= MIN_YEAR && gpa(facts) >= MIN_GPA && !conflictingScholarship(facts)`, with `MIN_YEAR = 2` and `MIN_GPA = 7.5`.
- **Say:**
  - "This is the whole eligibility decision: three comparisons. A model asked 'is this student eligible?' can be swayed by the two conditions that pass when the third fails, and it can't tell you which rule decided."
  - "The score is the same idea: fixed weights of 50% GPA, 20% year and 30% activities. That gives 45 + 15 + 20 = 80 every time, and the reason says so."
- **Screen:** the Neon SQL Editor tab. Run:

  ```sql
  SELECT question, jsonb_pretty(decomposition_json), jsonb_pretty(decisions_json), answer
  FROM qa_log ORDER BY created_at DESC LIMIT 1;
  ```

- **Point at:**
  - `decomposition_json`, the LLM's half: facts and decision names;
  - `decisions_json`, the rules' half: each result with `status`, `value`, `reason`, `factsUsed` and the `rule` that fired, e.g. `merit_eligibility.eligible`, `scholarship_strength.score`.
- **Say:** "Two columns, two kinds of AI, stored separately for every question."

### 3.4 Combination and LLM call 2: the final answer (9:45 – 10:45)

- **Screen:** the terminal, `LLM answer prompt, user message:`.
- **Point at:** the three blocks the application assembled:
  - `<documents>`: the same labelled excerpts;
  - `<decision_results>`: the three `DecisionResult`s as JSON, `"value" : true`, `"value" : "FINANCIAL"`, `"value" : 80`;
  - `<question>`: the question.
- **Say:**
  - "This is the combination step, and it's plain application code: excerpts in one block, rule results in another."
  - "The system prompt tells Claude that a decided value is the outcome. It explains it and cites the rules, and it must not re-evaluate it."
- **Point at:** `LLM answer reply:`, the final text with its `(Scholarship_Rules.pdf — Page 2)` citations; then `Ask for organization …: ANSWERED in … ms (3 decision(s), 1 reference(s))`.
- **Screen:** DevTools → Network → the `stream` request (`/api/ask/stream`) → **EventStream** (or **Response**).
- **Point at:** the `answer` events, each holding the answer so far, then `done` with `answer`, `outcome: "ANSWERED"`, `references: [{number, document, page, url}]`, and `decisionsUsed` (the same three results).
- **Say:** "The API returns the decisions with the answer, which is how the page can show 'How this was decided'."

### 3.5 Contrast: a missing fact (10:45 – 11:15)

- **Screen:** the public page.
- **Do:** ask **A8**, *"I have a GPA of 8.4. Am I eligible for the merit scholarship?"*
- **Point at:**
  - **How this was decided** shows **Merit scholarship eligibility: Needs more details** (status `INSUFFICIENT_FACTS`), with the reason "Eligibility can't be decided without: year.";
  - the answer asks for the year of study instead of guessing.
- **Optional:** in the terminal, `System 1: 2 decision(s) …: merit_eligibility=INSUFFICIENT_FACTS, policy_category=FINANCIAL`.
- **Say:** "When a fact is missing, the rule says so and the model asks. Nothing is assumed."

---

## 4. Multi-tenant isolation (11:15 – 13:15)

### 4.1 Two organizations, two knowledge bases (11:15 – 11:35)

- **Screen:** the incognito window with Globex Corporation's **Knowledge base**: Expense_Policy, Leave_Policy, Remote_Work_Policy.
- **Say:** "A second organization, a company's HR department, with completely different documents on the same platform."

### 4.2 Cross-questions return "not found" (11:35 – 12:20)

- **Do:**
  1. On Globex's **Assistant** page, click **Open**.
  2. Ask **B7**, Acme's question: *"I'm a 3rd year student with a GPA of 8.2. Am I eligible for the merit scholarship?"*
- **Point at:** **NOT IN THE DOCUMENTS**: "I couldn't find the answer to that in Globex Corporation's documents…". There are no sources and no rule checks.
- **Do:** on Acme's public page, ask **A11**, Globex's question: *"How many days of paid annual leave does an employee get?"*
- **Point at:** "not found" for Acme. It never says 25 days, which is Globex's figure.
- **Do:** ask both assistants **the same question**, A4 and B3: *"How do I apply for a leave of absence?"*
- **Point at:**
  - Acme: students, 4 weeks before the semester, Attendance_Policy.pdf — Page 3;
  - Globex: employees, 8 weeks ahead, unpaid, Leave_Policy.pdf — Page 3.
- **Say:** "Same words, two different answers, each only from its own organization's documents. The organization filter is inside the retrieval SQL, so the model never even sees another organization's text. Isolation doesn't depend on the model behaving."

### 4.3 Tokens and rotation (12:20 – 12:50)

- **Screen:** Acme's **Assistant** page.
- **Do:**
  1. Click **Regenerate link** and confirm.
  2. Point at "New link created".
  3. Reload the demo external page.
- **Point at:** the widget now says *"This assistant link is not valid. It may have been replaced…"*, and its input is disabled.
- **Say:** "Rotating the token cuts off the old embed immediately, because every request checks the database. And an assistant token can never read the dashboard API."
- **Optional:** in a terminal, show the token being refused by the dashboard API:

  ```bash
  curl -s localhost:8080/api/dashboard/documents -H "Authorization: Bearer ast_…"
  ```

  It returns `{"error":"UNAUTHORIZED",…}` with status 401.

### 4.4 The proof: isolation tests (12:50 – 13:15)

- **Screen:** the terminal tab with the `MultiTenantIsolationIntegrationTest` run, showing `Tests run: 6, Failures: 0`. Then [`docs/isolation-tests.md`](isolation-tests.md).
- **Say:**
  - "Six automated tests attack isolation from every side: cross-organization questions, assistant tokens on every dashboard endpoint, one organization's login on another's documents (a 404, identical to a document that doesn't exist), and forged or unsigned tokens."
  - "All pass, and they fail if the organization filter is removed from the code."

---

## Wrap-up (13:15 – 13:45)

- **Screen:** README → **Known limitations and production improvements**.
- **Say:**
  - "To recap:
    - the language model understands the question and explains the answer;
    - System 1 rules make the decisions, deterministically and in parallel;
    - application code connects them;
    - every answer cites its page and stays inside its organization."
  - "For production I'd add an async ingestion queue, S3 storage, rate limiting, multi-region deployment and per-organization rules. They're listed in the README. Thanks for watching."

---

## If something goes wrong on camera

| Symptom | Likely cause | Fix |
|---|---|---|
| The first question takes several seconds | Neon resuming from suspend | Expected once; warm up before recording |
| "The assistant is temporarily unavailable" | Bedrock throttling, wrong `BEDROCK_LLM_MODEL_ID`, or expired AWS credentials | The terminal log says which. Fix it, restart, and re-ask |
| An answer says "not found" for a covered question | Hybrid score under the 0.20 threshold | Check `Retrieval for org … top score …` in the log; lower `RETRIEVAL_MIN_SCORE` slightly (see README → Retrieval) |
| A different set of decisions than expected | The model's decomposition varies slightly between runs | The values are still decided by the rules. For a reliable take, rehearse with `node scripts/demo-data.mjs ask A7 A8` |
| An upload shows **Failed** | The reason is shown in the row (e.g. Bedrock unavailable) | Delete and upload again |
| Need a clean Acme for another take | The live account already has documents | Delete them in the dashboard, or register with another email |
