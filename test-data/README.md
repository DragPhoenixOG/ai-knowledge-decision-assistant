# Test data

There are four fictional organizations, each with its own documents. Vicky's Restro, the main
demo organization, Acme and Globex come with thirty-four questions and their expected answers.
The data is synthetic, written for this project, and contains no real people or institutions.

| | Organization | Documents | Questions |
|---|---|---|---|
| [`org-d/`](org-d/) | **Vicky's Restro** (main demo): a restaurant chain's menu, bookings, delivery, allergens, staff, hygiene, refunds, loyalty, suppliers and hours | 10 PDFs, 100 pages | D1–D15 |
| [`org-a/`](org-a/README.md) | **Acme University**: scholarships, attendance, academic calendar | 3 PDFs, 10 pages | A1–A12 |
| [`org-b/`](org-b/README.md) | **Globex Corporation**: HR leave, remote work, expenses | 3 PDFs, 8 pages | B1–B7 |
| [`org-c/`](org-c/) | **Ash Hospitality**: a hotel company's booking policy, house rules, services and an About page | 4 PDFs, 9 pages | C1–C11, in `LocalEmbeddingRetrievalIntegrationTest` |

- [`test-questions.md`](test-questions.md) lists every question, with its category, the organization it is asked to, the expected outcome, the pages to cite, the decisions that should run (and their values), and what a good answer says.
- [`test-questions.json`](test-questions.json) holds the same questions in machine-readable form, along with the three demo logins.

Every PDF is within the brief's limits: at most 20 pages and 10 MB. Org D's ten PDFs, at 10 pages
each, sit at `app.knowledge-base.max-documents` (10 documents) while staying well under the
20-page and 10 MB per-file limits; every other organization's PDFs are smaller, the largest being
5 pages and 10 KB.

## Loading it into a running backend

Start the backend first (see the root [README](../README.md)), with real Bedrock or with
`./mvnw spring-boot:test-run` for the offline fakes. Then, from the repository root:

```bash
node scripts/demo-data.mjs setup
```

This registers Vicky's Restro, Acme and Globex, or logs in if they already exist. `setup vickys`, `setup acme` or `setup globex` loads just one. It then uploads their PDFs,
skipping any that are already READY and replacing any that FAILED. At the end it prints each
organization's dashboard login and assistant URL, so it is safe to run again.

```bash
node scripts/demo-data.mjs ask
```

This asks all thirty-four questions to the right assistant. For each one it prints the outcome, the
cited pages, the decisions and the start of the answer, compares them with `test-questions.json`,
and prints `DIFFERS: …` for anything a person should look at.

Some useful variations:

- `ask D1 A5 A7 B3` asks only those questions.
- `--full` prints whole answers.
- `--api https://…` targets another backend; the default is `$API_BASE_URL` or `http://localhost:8080`.

The script needs Node 20+ and has no dependencies.

A model's wording varies from run to run, so a `DIFFERS` line about wording is something to review, not a test failure. A line starting `ISOLATION` is different: it would mean one organization's assistant cited another organization's document, and that must never happen.

To do the same by hand, register in the dashboard with the logins below and upload the PDFs from
`org-d/`, `org-a/` or `org-b/`:

| Organization | Email | Password |
|---|---|---|
| Vicky's Restro | `manager@vickys-restro.test` | `vickys-demo-2026` |
| Acme University | `admin@acme-university.test` | `acme-demo-2026` |
| Globex Corporation | `people@globex-corp.test` | `globex-demo-2026` |

These logins exist only to make the demo reproducible. Don't reuse them for anything real.

## How the PDFs are made

The PDFs are generated from the Markdown files in [`source/`](source/) by
[`generate_pdfs.py`](generate_pdfs.py), using ReportLab. Both the sources and the PDFs are
committed, so you only need to regenerate after editing a source:

```bash
pip install reportlab
```

```bash
python3 test-data/generate_pdfs.py
```

Some details of how they are built:

- **Fixed pages.** Page breaks are explicit (a line containing only `---` in the source), so page references such as "Scholarship_Rules.pdf — Page 2" stay stable. If a page's content would overflow onto an extra page, the script fails rather than shifting every later page number.
- **Real PDF features.** Every page has a running header (organization and title) and a "Page N of M" footer, like a real document. Their text is extracted along with the body text, so the chunker deals with the same clutter a real policy PDF has.
- **Repeatable output.** The output is byte-for-byte reproducible (ReportLab's invariant mode: no timestamps or random IDs), so regenerating doesn't produce git changes.

The page numbers the application reports are the PDF's own page numbers: PDFBox page 1 is the first page.
