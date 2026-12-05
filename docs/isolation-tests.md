# Multi-tenant isolation tests

## Summary

> Two organizations from different domains, a university (org A) and a company's HR
> department (org B), each upload their own PDFs. Asked a question that only org B's documents
> answer, org A's assistant replies "I couldn't find the answer to that in Acme University's
> documents", and the language model is never shown a word of org B's text. Org A's assistant
> token is rejected (401) by every dashboard endpoint, found by listing the app's routes at
> runtime. Org A's login token gets 404 for org B's documents, the same response as for an ID
> that never existed, so it can't even confirm they exist. Editing the login token to name
> org B, or stripping its signature, gets 401. All 6 tests pass, and they fail if either
> organization filter is removed from the code.

The suite is
[`MultiTenantIsolationIntegrationTest`](../backend/src/test/java/com/assistant/MultiTenantIsolationIntegrationTest.java).
It runs the real application (security filters, controllers, SQL on Postgres with pgvector, PDF
processing) and swaps only Amazon Bedrock for offline fakes, since isolation is enforced before
any AI call is made.

## The two organizations

| | Org A: Acme University | Org B: Globex Corporation |
|---|---|---|
| Documents | `Attendance_Policy.pdf`, `Scholarship_Rules.pdf` | `Leave_Policy.pdf`, `Remote_Work_Policy.pdf` |
| Only answerable here | "What is the minimum lecture attendance required to sit the final exam?" (75 percent) | "How many days of paid annual leave does an employee receive?" (25 days) |

## What was tested

Every "blocked" check has a control showing that the same request works for the organization
that owns the data. Without it, a request that was malformed anyway would also "pass".

| Test | Attack | Result |
|---|---|---|
| `orgAsAssistantCannotAnswerFromOrgBsDocuments` | Org A's assistant is asked org B's question. | Control: org B's assistant answers "25 days", citing `Leave_Policy.pdf`. Org A's assistant returns `200` with `"outcome": "NOT_IN_KNOWLEDGE_BASE"`, an answer naming Acme University, no references and no decisions. Nothing from org B appears in the response or in org A's `qa_log`, and none of org B's excerpts reached the LLM. The same holds when org B's sentence is pasted word for word as the question, and in reverse (org B asked org A's attendance question). |
| `whenOrgAsAssistantDoesAnswerOnlyOrgAsExcerptsReachTheLlm` | A question that is half org A's (attendance), half org B's (annual leave). | Org A's assistant answers the attendance half ("75 percent") and not the leave half. Every excerpt sent to the LLM and every reference comes from org A's documents. |
| `orgAsAssistantTokenIsRejectedByEveryDashboardEndpoint` | Org A's public assistant token is used as a dashboard credential. | The endpoint list is read from Spring's handler mappings at runtime, so a dashboard endpoint added later is covered automatically. Today that is 9 endpoints. Each returns `401 UNAUTHORIZED` for the token as a `Bearer` header, as `?access_token=` and as a raw header. Afterwards the token is unchanged (regenerate didn't run), the document is still there (delete didn't run) and nothing was uploaded. Control: org A's JWT gets 2xx from all 9. A dashboard JWT is likewise rejected as an assistant token (`401 INVALID_ASSISTANT_TOKEN`). |
| `orgAsJwtCannotFetchOrDeleteOrgBsDocumentsAndLearnsNothingAboutThem` | Org A's JWT is used on org B's document ID. | Org A's list shows only its own two documents. `GET` and `DELETE` on org B's document return `404 DOCUMENT_NOT_FOUND`, **byte-for-byte identical** to the response for a random ID that never existed (no existence leak). Org B's document is untouched: still `READY`, same chunk count, stored file still on disk. Control: org A can fetch and delete its own document. |
| `everyOtherDashboardReadIsScopedToTheCallersOrganization` | Both organizations are used, then org A reads everything it can. | `/me`, `/assistant` and `/usage` return only org A's account, token and questions (1 asked, not org B's 2). Retrieval preview of org B's exact sentence scores only org A's chunks. Rotating org A's assistant token leaves org B's token working. |
| `editingOrUnsigningTheJwtCannotSwitchToAnotherOrganization` | Org A's real JWT with its organization ID (`sub`) changed to org B's, and the same claims with `"alg": "none"` and no signature. | Both get `401 UNAUTHORIZED` on `/documents`, `/me` and `/usage`. Control: the untouched token still works, for org A. |

## Results

Run on 2026-12-03 against PostgreSQL 16.16 with pgvector 0.8.7 (a scratch database; the
project's own database is Neon), with the offline AI fakes:

```text
orgAsAssistantCannotAnswerFromOrgBsDocuments                          PASS  0.81 s
whenOrgAsAssistantDoesAnswerOnlyOrgAsExcerptsReachTheLlm              PASS  0.32 s
orgAsAssistantTokenIsRejectedByEveryDashboardEndpoint                 PASS  0.48 s
orgAsJwtCannotFetchOrDeleteOrgBsDocumentsAndLearnsNothingAboutThem    PASS  0.36 s
everyOtherDashboardReadIsScopedToTheCallersOrganization               PASS  0.50 s
editingOrUnsigningTheJwtCannotSwitchToAnotherOrganization             PASS  0.32 s
Tests run: 6, Failures: 0, Errors: 0   (full backend suite: 79 tests, all passing)
```

**The tests can fail.** To check that they would catch a real regression, each organization
filter was removed in turn and the suite re-run (the code was restored afterwards):

| Code change | Result |
|---|---|
| Retrieval SQL without `WHERE c.organization_id = :organizationId AND d.organization_id = :organizationId` | 3 tests fail: org B's `Leave_Policy.pdf` shows up in org A's retrieval preview; org A's answer to the mixed question quotes org B's annual-leave rule; and org B's own answer cites another tenant's document (`HR_Policy.pdf`, left in the scratch database by an earlier manual test) |
| Document lookup by ID alone (`findById` instead of `findByIdAndOrganizationId`) | `orgAsJwtCannotFetchOrDeleteOrgBsDocumentsAndLearnsNothingAboutThem` fails: org A gets `200` for org B's document |

## How isolation is enforced

- **Identity comes only from a credential, never from the request.** Dashboard calls take the
  organization from the `sub` claim of an HS256-signed JWT (24 h). No endpoint accepts an
  organization ID as a parameter. Visitor calls (`/api/ask`) resolve the organization from the
  assistant token (256 random bits) and nothing else.
- **The two credentials can't be swapped.** Bearer tokens are only read on `/api/dashboard/**`,
  and an assistant token is not a valid JWT. A JWT is not a valid assistant token.
- **Every query is scoped.** Repository methods and the retrieval SQL all filter by
  `organization_id`. A lookup of another organization's row comes back empty, which becomes the
  same 404 as a missing row.
- **The schema backs it up.** A composite foreign key ties each chunk to a document **of the
  same organization** (`fk_chunks_document_same_org`), and each `qa_log` row to an assistant of
  the same organization. A bug can't file org B's chunk under org A.
- **Files are stored per organization** (`storage/{organizationId}/{documentId}.pdf`), and
  deletion is keyed by both IDs.
- **The LLM only sees what retrieval returns**, and retrieval is scoped. Isolation doesn't
  depend on the model following instructions.

There is no Postgres row-level security: scoping is done in the application's queries, which
these tests and the schema constraints cover.

## Related tests

Isolation is also checked where each feature is built:

| Test | Checks |
|---|---|
| `RetrievalIsolationIntegrationTest.searchScopedToOneOrganizationNeverReturnsAnotherOrganizationsChunks` | Retrieval service level, both directions |
| `AskPipelineIntegrationTest.questionOnlyAnotherOrganizationCanAnswerIsNotFoundAndNeverReachesTheLlm` | The `/api/ask` pipeline and its audit rows |
| `AuthAndTenantIsolationIntegrationTest.eachOrganizationsJwtOnlySeesItsOwnAccount`, `dashboardRejectsMissingForgedExpiredAndAssistantTokens` | JWTs signed with another key, expired JWTs, assistant tokens |
| `DocumentUploadIntegrationTest.deleteRemovesChunksAndFileAndOtherOrgsGet404` | Listing and deleting across organizations |
| `AssistantIntegrationTest.regeneratingKillsTheOldTokenImmediatelyAndOnlyForThatOrg` | Token rotation is per organization |
| `SchemaIntegrationTest.documentLookupIsScopedToOwningOrganization`, `chunkCannotBeFiledUnderAnotherOrganizationThanItsDocument` | Repository scoping and the composite foreign key |
| `AskPipelineIntegrationTest.usagePageShowsOnlyTheOrganizationsOwnCountsAndQuestions` | Usage counts and recent questions |
| `AskPipelineIntegrationTest.aReferenceLinkOpensOnlyTheCitedPageAndOnlyAsSigned` | A citation link serves only the cited page. Pointed at another page, another document or another organization's token, or with a forged or missing signature, it gets the same 404 as a missing document. It expires (410) and dies with a token rotation (401) |

## Running them

From `backend/`, with `DATABASE_*` (or `TEST_DATABASE_*`) in `.env` pointing at a Postgres
with pgvector, e.g. a Neon branch:

```bash
./mvnw test -Dtest=MultiTenantIsolationIntegrationTest
```

The tests create their own organizations and delete them afterwards. Other organizations'
data in the same database doesn't affect the result; it only gives the tests more data that
must stay invisible.
