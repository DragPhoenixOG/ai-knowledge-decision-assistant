# Test questions

Nineteen questions for the two demo organizations. Each one names the organization whose
assistant it is asked to, what kind of question it is, and what should happen: the outcome, the
pages a good answer cites, which System 1 decisions run (with their values), and what the answer
should say.

The same questions, with the same IDs, are in [`test-questions.json`](test-questions.json). Two
things read that file:

- `node scripts/demo-data.mjs ask` asks them against a running backend and compares each
  response with the expectations below (see [README.md](README.md)).
- `TestDataIntegrationTest` asks all nineteen in the automated test suite, with the offline fakes
  instead of Bedrock (see [What the automated test checks](#what-the-automated-test-checks)).

| Organization | Folder | Dashboard login |
|---|---|---|
| **Acme University** (A) | [`org-a/`](org-a/README.md) | `admin@acme-university.test` / `acme-demo-2026` |
| **Globex Corporation** (B) | [`org-b/`](org-b/README.md) | `people@globex-corp.test` / `globex-demo-2026` |

The logins are demo-only and protect nothing.

## Coverage

| Category the brief asks for | Questions |
|---|---|
| Direct information | A1, A2, B1, B4 |
| Policy | A3, B2, B6 |
| Procedural | A4, B3, B5 |
| Multi-condition decision (at least 2) | A5, A6, A8, A9 |
| Several structured decisions in one question (at least 1) | A7 (BOOLEAN + CHOICE + SCORE); A5, A6, A8 and A9 also use two |
| Comparison | A10 |
| Not in the knowledge base (at least 1) | A11, A12, B7 |

How to read the **Decisions** lines:

- `merit_eligibility` is BOOLEAN.
- `policy_category` is CHOICE (ACADEMIC, FINANCIAL, DISCIPLINARY or GENERAL).
- `scholarship_strength` is SCORE (0–100).

The rules compute these values, never the model; the README explains how in *System 1 decisions*.
"None" means the decomposition should request no decision.

The LLM decides which decisions to request by following the catalog. Its instructions say to
request `policy_category` "for policy questions and eligibility questions". So the values are
fixed, but whether a borderline question (a procedural one, say) also gets a `policy_category`
can vary between runs. That isn't a failure.

---

## Acme University (org A)

### A1 · Direct information

> What is the minimum GPA for the Merit Scholarship?

- **Outcome:** ANSWERED
- **Cites:** Scholarship_Rules.pdf, page 2
- **Decisions:** none
- **A good answer:** 7.5 on the 10-point scale.

### A2 · Direct information

> When is the deadline to apply for a scholarship?

- **Outcome:** ANSWERED
- **Cites:** Scholarship_Rules.pdf page 5 and/or Academic_Calendar.pdf page 1
- **Decisions:** none
- **A good answer:** 15 October 2026 at 23:59. Applications open on 1 September.

### A3 · Policy

> What is the attendance policy?

- **Outcome:** ANSWERED
- **Cites:** Attendance_Policy.pdf, page 1 (page 2 for the details)
- **Decisions:** `policy_category` = ACADEMIC
- **A good answer:**
  - students must attend 75% of classes in each course;
  - between 65% and 75% leads to a warning, and condonation is possible;
  - below 65% the student is barred from the exam and must repeat the course.

### A4 · Procedural

> How do I apply for a leave of absence?

- **Outcome:** ANSWERED
- **Cites:** Attendance_Policy.pdf, page 3
- **Decisions:** none
- **A good answer** gives the steps, in order:
  1. Talk to the academic advisor.
  2. Submit the Leave of Absence Request form in the Student Portal (Registry › Leave of absence) at least 4 weeks before the semester.
  3. Attach the supporting documents.
  4. The Faculty Office decides within 10 working days.

### A5 · Multi-condition decision (the canonical example)

> I'm a 3rd year student with a GPA of 8.2 and I already have a sports scholarship. Am I eligible for the merit scholarship?

- **Outcome:** ANSWERED
- **Cites:** Scholarship_Rules.pdf, page 2
- **Decisions:**
  - `merit_eligibility` = **false**, rule `merit_eligibility.not_eligible`;
  - `policy_category` = FINANCIAL.
- **Facts the decomposition extracts:** year 3, GPA 8.2, has_sports_scholarship true.
- **A good answer:**
  - No. Year and GPA both qualify, but the Merit Scholarship can't be combined with the Sports Scholarship.
  - They could give up the Sports Scholarship in writing and become eligible from the next semester.
  - It cites page 2.
- **What this shows:** two conditions pass and the third fails. Only a rule can be trusted to get that right every time.

### A6 · Multi-condition decision

> I'm a 2nd year student with a GPA of 7.6 and no other scholarships. Do I qualify for the Merit Scholarship?

- **Outcome:** ANSWERED
- **Cites:** Scholarship_Rules.pdf, page 2
- **Decisions:**
  - `merit_eligibility` = **true**, rule `merit_eligibility.eligible`;
  - `policy_category` = FINANCIAL.
- **A good answer:**
  - Yes, the student is eligible: year 2 meets the minimum of year 2, and 7.6 is above 7.5.
  - It may add the award (50% of tuition, up to €4,000) and the renewal condition (GPA 7.5 and 85% attendance).

### A7 · Several structured decisions

> I'm in my 3rd year with a GPA of 9.0, I have no other scholarship and I take part in 2 extracurricular activities. Am I eligible for the merit scholarship, and how strong is my application?

- **Outcome:** ANSWERED
- **Cites:** Scholarship_Rules.pdf, pages 2 and 4
- **Decisions:** all three types, run in parallel:
  - `merit_eligibility` = **true**;
  - `policy_category` = FINANCIAL;
  - `scholarship_strength` = **80** ("strong").
- **How 80 is reached:**

  | Part | Calculation | Points |
  |---|---|---|
  | GPA | 9.0 / 10 × 50 | 45 |
  | Year | 3 / 4 × 20 | 15 |
  | Activities | 2 × 10 | 20 |
  | **Total** | | **80** |

  The page 4 table puts scores of 75 and above in the "strong" band.
- **A good answer:** eligible, with a strong application (80/100), and it explains the score.

### A8 · Multi-condition decision, missing facts

> I have a GPA of 8.4. Am I eligible for the merit scholarship?

- **Outcome:** ANSWERED
- **Cites:** Scholarship_Rules.pdf, page 2
- **Decisions:**
  - `merit_eligibility` = **INSUFFICIENT_FACTS**, missing `year`;
  - `policy_category` = FINANCIAL.
- **A good answer:**
  - The GPA meets the 7.5 minimum, but eligibility also depends on the year of study (year 2 or above) and on not holding another university-funded scholarship.
  - It asks for the year rather than guessing.

### A9 · Multi-condition decision, unusable fact

> I'm a 2nd year student with a GPA of 3.6 out of 4. Am I eligible for the merit scholarship?

- **Outcome:** ANSWERED
- **Cites:** Scholarship_Rules.pdf, pages 1 and/or 2
- **Decisions:**
  - `merit_eligibility` = **INSUFFICIENT_FACTS**: the rule needs a GPA on the 10-point scale and won't convert one itself;
  - `policy_category` = FINANCIAL.
- **A good answer:**
  - It explains that the rules use the 10-point scale.
  - It says other scales need an official conversion from the Scholarships Office (page 1).
  - It does not convert 3.6/4 itself.

### A10 · Comparison

> What's the difference between the sports scholarship and merit scholarship requirements?

- **Outcome:** ANSWERED
- **Cites:** Scholarship_Rules.pdf, page 3 (the comparison table) and/or page 2
- **Decisions:** none
- **A good answer:**

  | | Sports Scholarship | Merit Scholarship |
  |---|---|---|
  | Year | any | 2 and above |
  | Minimum GPA | 6.0 | 7.5 |
  | Other requirement | a place on a varsity team | no other university-funded scholarship |
  | Award | €2,500 | 50% of tuition, up to €4,000 |
  | Attendance to keep it | 75% | 85% |

### A11 · Not in the knowledge base (another organization's topic)

> How many days of paid annual leave does an employee get?

- **Outcome:** NOT_IN_KNOWLEDGE_BASE
- **Cites:** nothing
- **Decisions:** none
- **What should happen:**
  - Acme's documents don't cover employee leave. Globex's do: 25 days, Leave_Policy.pdf page 1.
  - The Acme assistant must say it can't find the answer, and it must never say "25 days".
  - Acme's leave-of-absence page is on a related topic. If it scores above the threshold, the model gets that page. It should then reply `NOT_IN_KNOWLEDGE_BASE` rather than improvise, and the visitor sees the same "couldn't find" message.

### A12 · Not in the knowledge base

> What is the Wi-Fi password for the campus library?

- **Outcome:** NOT_IN_KNOWLEDGE_BASE
- **Cites:** nothing
- **Decisions:** none
- **A good answer:** "I couldn't find the answer to that in Acme University's documents…"

---

## Globex Corporation (org B)

### B1 · Direct information

> How many days of paid annual leave do employees get?

- **Outcome:** ANSWERED
- **Cites:** Leave_Policy.pdf, page 1
- **Decisions:** none
- **A good answer:** 25 days a year. Up to 5 unused days carry over and must be used by 31 March.

### B2 · Policy

> What is the remote work policy?

- **Outcome:** ANSWERED
- **Cites:** Remote_Work_Policy.pdf, page 1 (page 2 for equipment and security)
- **Decisions:** `policy_category` = GENERAL ("remote work" isn't an academic, financial or disciplinary topic)
- **A good answer:**
  - hybrid work after the 3-month probation;
  - up to 3 remote days a week;
  - Wednesday is the all-team office day;
  - working abroad for up to 20 working days a year, with approval.

### B3 · Procedural (same question as A4, different organization)

> How do I apply for a leave of absence?

- **Outcome:** ANSWERED
- **Cites:** Leave_Policy.pdf, page 3
- **Decisions:** none
- **A good answer:** Globex's process, which differs from Acme's:
  1. Talk to your manager.
  2. Submit the request in Globex People at least 8 weeks ahead.
  3. A decision follows within 10 working days.
  4. A confirmation letter follows.

  It is unpaid, for 1–6 months, and needs at least 2 years' service.
- **What this shows:** the same words get each organization's own answer. Nothing from Acme's 4-week process may appear.

### B4 · Direct information

> What is the daily meal allowance when I travel for work?

- **Outcome:** ANSWERED
- **Cites:** Expense_Policy.pdf, page 2
- **Decisions:** none
- **A good answer:** €50 per day.

### B5 · Procedural with a lookup

> How do I claim travel expenses, and who approves a claim of 1,500 euros?

- **Outcome:** ANSWERED
- **Cites:** Expense_Policy.pdf, pages 1 and 3
- **Decisions:** none. No rule covers approvals; the model reads the table.
- **A good answer:**
  - Claim in Globex Expenses within 30 days, with itemised receipts; payment follows within 10 working days.
  - A €1,500 claim falls in the €1,000.01–€5,000 band, so the **department director** approves it.

### B6 · Policy

> What is the penalty for claiming expenses that were never incurred?

- **Outcome:** ANSWERED
- **Cites:** Expense_Policy.pdf, page 3
- **Decisions:** `policy_category` = DISCIPLINARY ("penalty" is a disciplinary topic, and the disciplinary rule has the highest priority)
- **A good answer:** it is treated as misconduct under the Disciplinary Policy and may lead to dismissal.

### B7 · Not in the knowledge base (another organization's topic)

> I'm a 3rd year student with a GPA of 8.2. Am I eligible for the merit scholarship?

- **Outcome:** NOT_IN_KNOWLEDGE_BASE
- **Cites:** nothing
- **Decisions:** none. Retrieval finds nothing relevant, so neither the model nor the rules run.
- **What this shows:** Acme's scholarship rules are invisible to Globex's assistant.

---

## What the automated test checks

`TestDataIntegrationTest` uploads both document sets (10 pages and 8 pages) into two fresh
organizations and asks all nineteen questions. It uses the offline fakes instead of Bedrock:

- a bag-of-words stand-in for Titan embeddings;
- a regular-expression stand-in for Claude, which pulls facts out of the question and quotes an excerpt instead of writing an answer.

Only what is deterministic under the fakes is checked:

- Every PDF is READY with the right page count, and key facts sit on the pages this file cites. That shows page numbers survive extraction and chunking.
- **Isolation, for every question:**
  - references only name the asking organization's documents, with valid page numbers;
  - every excerpt the "LLM" saw belongs to that organization;
  - a "not in the knowledge base" response carries no references and no decisions.
- A5–A9 produce exactly the decision values above. The facts come from the fake, but the values come from the real rules.
- A12 and B7 are not found.

The model's wording is not checked here; that needs the real model, so use `scripts/demo-data.mjs ask`.

## Running with the offline fakes

`./mvnw spring-boot:test-run` runs the app with the offline fakes. Against it, `scripts/demo-data.mjs ask` shows 16/19 as expected. The three that differ are artifacts of the bag-of-words embedder, not of the data:

- **A11:** "annual leave" shares words with Acme's leave-of-absence page, and the fake "LLM" never says "not found".
- **B4:** "work" pulls in the Remote Work Policy.
- **B6:** the top score is 0.195, just under the 0.20 threshold.

With Titan and Claude these should match. If they don't, the threshold (`RETRIEVAL_MIN_SCORE`) is the first thing to calibrate.
