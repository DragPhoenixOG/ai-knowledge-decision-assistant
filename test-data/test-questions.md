# Test questions

Thirty-four questions for three demo organizations. Each one names the organization whose
assistant it is asked to, what kind of question it is, and what should happen: the outcome, the
pages a good answer cites, which System 1 decisions run (with their values), and what the answer
should say.

Vicky's Restro (org D) comes first and is the main demo organization: a restaurant chain with 10
PDFs of 10 pages each, one at the document count limit
(`app.knowledge-base.max-documents`), with content sized like a real business rather than the
2–5 page documents in org A/B. Acme and Globex are the original two demo organizations and keep
their own fully-worked multi-condition decision examples (the Merit Scholarship rules), which a
restaurant has no equivalent of.

The same questions, with the same IDs, are in [`test-questions.json`](test-questions.json). Two
things read that file:

- `node scripts/demo-data.mjs ask` asks them against a running backend and compares each
  response with the expectations below (see [README.md](README.md)).
- `TestDataIntegrationTest` asks all thirty-four in the automated test suite, with the offline
  fakes instead of Bedrock (see [What the automated test checks](#what-the-automated-test-checks)).

| Organization | Folder | Dashboard login |
|---|---|---|
| **Vicky's Restro** (D) — main demo | [`org-d/`](org-d/) | `manager@vickys-restro.test` / `vickys-demo-2026` |
| **Acme University** (A) | [`org-a/`](org-a/README.md) | `admin@acme-university.test` / `acme-demo-2026` |
| **Globex Corporation** (B) | [`org-b/`](org-b/README.md) | `people@globex-corp.test` / `globex-demo-2026` |

The logins are demo-only and protect nothing. Ash Hospitality (org C) is a fourth organization
with its own PDFs; its questions (C1–C11) live only in `LocalEmbeddingRetrievalIntegrationTest`,
not in `test-questions.json` or here, so it is not part of the thirty-four.

## Coverage

| Category the brief asks for | Questions |
|---|---|
| Direct information | D1, D2, D7, D8, D11, D15, A1, A2, B1, B4 |
| Policy | D3, D5, D6, D10, D12, A3, B2, B6 |
| Procedural | D4, A4, B3, B5 |
| Multi-condition decision (at least 2) | A5, A6, A8, A9 |
| Several structured decisions in one question (at least 1) | A7 (BOOLEAN + CHOICE + SCORE); A5, A6, A8 and A9 also use two |
| Comparison | D9, A10 |
| Not in the knowledge base (at least 1) | D13, D14, A11, A12, B7 |

How to read the **Decisions** lines:

- `merit_eligibility` is BOOLEAN. Specific to Acme's Merit Scholarship rules; no other
  organization's documents define anything for it to decide.
- `policy_category` is CHOICE (ACADEMIC, FINANCIAL, DISCIPLINARY or GENERAL). Generic: it runs for
  any organization's policy questions, keyed only on the question's topic words.
- `scholarship_strength` is SCORE (0–100). Also specific to Acme.

The rules compute these values, never the model; the README explains how in *System 1 decisions*.
"None" means the decomposition should request no decision.

The LLM decides which decisions to request by following the catalog. Its instructions say to
request `policy_category` "for policy questions and eligibility questions". So the values are
fixed, but whether a borderline question (a procedural one, say) also gets a `policy_category`
can vary between runs. That isn't a failure.

---

## Vicky's Restro (org D) — main demo organization

A restaurant chain. There is no `merit_eligibility` or `scholarship_strength` decision here —
those are specific to Acme's scholarships — so the only System 1 decision a restaurant question
can trigger is `policy_category`, and it lands on FINANCIAL, DISCIPLINARY or GENERAL depending on
the question's wording, never ACADEMIC (nothing here is about grades, exams or attendance).

### D1 · Direct information

> How much does the Butter Chicken cost?

- **Outcome:** ANSWERED
- **Cites:** Menu_and_Pricing.pdf, page 4
- **Decisions:** none
- **A good answer:** Rs. 420.

### D2 · Direct information

> What is the delivery fee, and when is delivery free?

- **Outcome:** ANSWERED
- **Cites:** Delivery_and_Takeaway_Policy.pdf, page 2
- **Decisions:** none
- **A good answer:** Rs. 40 on orders under Rs. 1,000; free at Rs. 1,000 or more.

### D3 · Policy

> What is the food allergy policy?

- **Outcome:** ANSWERED
- **Cites:** Allergen_and_Dietary_Information.pdf, page 2 (page 5 for nut-free preparation)
- **Decisions:** `policy_category` = GENERAL ("allergy" isn't a financial, disciplinary or academic topic)
- **A good answer:**
  - Tell the server before ordering, not after the food arrives; the kitchen is not an
    allergen-free environment, even for dishes labelled GF or VG.
  - A severe allergy (one that has caused anaphylaxis) should ask about the nut-free prep option.

### D4 · Procedural

> How do I book a table for a group of 10?

- **Outcome:** ANSWERED
- **Cites:** Reservation_and_Seating_Policy.pdf, pages 1 and 4; Menu_and_Pricing.pdf page 9
- **Decisions:** none
- **A good answer:**
  - Book through the app or by phone, up to 30 days ahead.
  - A party of 8 or more needs a Rs. 500 deposit, deducted from the final bill.
  - A party of 10 or more must also pre-order from the menu at least 24 hours ahead.

### D5 · Policy

> What is the refund policy for a billing error?

- **Outcome:** ANSWERED
- **Cites:** Refund_and_Complaint_Policy.pdf, pages 4 and 7
- **Decisions:** `policy_category` = FINANCIAL (`refund` is a financial topic)
- **A good answer:**
  - A billing complaint is checked against the till record first; the guest isn't asked to prove it.
  - Refunds are approved by a Shift Manager up to Rs. 1,000, a Branch Manager up to Rs. 5,000, and
    an Area Manager above that.

### D6 · Policy

> What is the policy on staff harassment?

- **Outcome:** ANSWERED
- **Cites:** Refund_and_Complaint_Policy.pdf, page 8, or Staff_Handbook.pdf, pages 6 and 7 — both
  documents cover staff harassment and cross-reference each other
- **Decisions:** `policy_category` = DISCIPLINARY (`harassment` is a disciplinary topic, checked
  first, same as B6)
- **A good answer:**
  - Escalated to HR within 24 hours, independently of the branch's own management chain.
  - A confirmed finding can skip straight to suspension or termination, rather than starting at a
    verbal warning.

### D7 · Direct information

> What temperature must the fridge be kept at?

- **Outcome:** ANSWERED
- **Cites:** Health_and_Hygiene_Standards.pdf, page 2
- **Decisions:** none
- **A good answer:** 5°C or below.

### D8 · Direct information

> How many loyalty points do I earn per 100 rupees spent, and how do I redeem them?

- **Outcome:** ANSWERED
- **Cites:** Loyalty_Program_and_Promotions.pdf, pages 2 and 4
- **Decisions:** none
- **A good answer:** 1 point per Rs. 100 spent; 100 points redeem for a Rs. 100 discount, in
  multiples of 100.

### D9 · Comparison

> What's the difference between ordering delivery and ordering takeaway?

- **Outcome:** ANSWERED
- **Cites:** Delivery_and_Takeaway_Policy.pdf, pages 2 and 5
- **Decisions:** none
- **A good answer:**

  | | Delivery | Takeaway |
  |---|---|---|
  | Fee | Rs. 40, free above Rs. 1,000 | none |
  | Discount | none | 10% off the food total |
  | Typical time | ~45 minutes | collected by the guest |
  | Combos | not available | available |

### D10 · Policy

> What is the complaint policy for unresolved food quality issues?

- **Outcome:** ANSWERED
- **Cites:** Refund_and_Complaint_Policy.pdf, pages 2, 3 and 10
- **Decisions:** `policy_category` = GENERAL ("complaint" matches no financial, disciplinary or
  academic keyword)
- **A good answer:** a complaint is acknowledged within 24 hours and the branch aims to resolve it
  within 48 hours; three or more complaints about the same branch in 60 days are escalated
  directly to the Area Manager.

### D11 · Direct information

> What are the restaurant's opening hours on weekdays?

- **Outcome:** ANSWERED
- **Cites:** Opening_Hours_and_Holiday_Schedule.pdf, page 1
- **Decisions:** none
- **A good answer:** 11:00 am to 11:00 pm, Monday to Thursday (11:00 am to midnight Friday to
  Sunday).

### D12 · Policy

> What is the local sourcing policy for ingredients?

- **Outcome:** ANSWERED
- **Cites:** Supplier_and_Procurement_Policy.pdf, page 3
- **Decisions:** `policy_category` = GENERAL ("sourcing" and "supplier" match no financial,
  disciplinary or academic keyword)
- **A good answer:** at least 30% of fresh produce, by purchase value, comes from farms within
  100 km of the branch they supply, checked against invoices.

### D13 · Not in the knowledge base (another organization's topic)

> What is the minimum GPA for the Merit Scholarship?

- **Outcome:** NOT_IN_KNOWLEDGE_BASE
- **Cites:** nothing
- **Decisions:** none
- **What this shows:** Acme's scholarship rules are invisible to Vicky's Restro's assistant, the
  same isolation A11/B7 show between the other organizations.

### D14 · Not in the knowledge base

> Do you offer valet parking?

- **Outcome:** NOT_IN_KNOWLEDGE_BASE
- **Cites:** nothing
- **Decisions:** none
- **A good answer:** "I couldn't find the answer to that in Vicky's Restro's documents…"

### D15 · Direct information

> How many hours' notice must a supplier give for a food recall?

- **Outcome:** ANSWERED
- **Cites:** Supplier_and_Procurement_Policy.pdf, page 8
- **Decisions:** none
- **A good answer:** within 2 hours of the recall being issued; affected stock is pulled from
  every branch that received it immediately.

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

`TestDataIntegrationTest` uploads all three document sets (10, 10 and 8 PDFs respectively) into
three fresh organizations and asks all thirty-four questions. It uses the offline fakes instead
of Bedrock:

- a bag-of-words stand-in for Titan embeddings;
- a regular-expression stand-in for Claude, which pulls facts out of the question and quotes an excerpt instead of writing an answer.

Only what is deterministic under the fakes is checked:

- Every PDF is READY with the right page count, and key facts sit on the pages this file cites. That shows page numbers survive extraction and chunking.
- **Isolation, for every question:**
  - references only name the asking organization's documents, with valid page numbers;
  - every excerpt the "LLM" saw belongs to that organization;
  - a "not in the knowledge base" response carries no references and no decisions.
- D3, D5, D6, D10, D12 and A3, A5, A6, A7, A8, A9, B2 produce exactly the decision values above.
  The facts come from the fake, but the values come from the real rules.
- A12, B7, D13 and D14 are not found.

The model's wording is not checked here; that needs the real model, so use `scripts/demo-data.mjs ask`.

## Running with the offline fakes

`./mvnw spring-boot:test-run` runs the app with the offline fakes. Against it,
`scripts/demo-data.mjs ask` shows 31/34 as expected. The three that differ are artifacts of the
bag-of-words embedder, not of the data:

- **A11:** "annual leave" shares words with Acme's leave-of-absence page, and the fake "LLM" never says "not found".
- **B4:** "work" pulls in the Remote Work Policy.
- **B6:** the top score is 0.195, just under the 0.20 threshold.

With Titan and Claude these should match. If they don't, the threshold (`RETRIEVAL_MIN_SCORE`) is the first thing to calibrate.
