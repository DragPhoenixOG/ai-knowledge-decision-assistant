# Error handling

Every error the API returns has the same JSON shape, and nothing else:

```json
{"error": "LLM_UNAVAILABLE", "message": "The assistant is temporarily unavailable. Please try again in a moment."}
```

- `error` is a stable code for programs; `message` is safe to show to a person as-is (the
  dashboard and the visitor page do exactly that).
- Known failures get their own code and a specific message ("PDF has 21 pages; maximum is 20.").
- Upstream failures (Amazon Bedrock, the database) and bugs are logged in full on the server
  (exception, AWS status code and request ID, SDK attempt count, stack trace) and answered with a
  generic message. AWS error text, ARNs, account IDs, model IDs, SQL and stack traces never
  reach the client.
- "Not in the knowledge base" is **not** an error: it is a normal `200` answer with
  `"outcome": "NOT_IN_KNOWLEDGE_BASE"`, which the visitor page shows in a neutral style.

One `@RestControllerAdvice` produces all of this
([`GlobalExceptionHandler`](../backend/src/main/java/com/assistant/common/GlobalExceptionHandler.java));
Spring Security's 401/403 use the same shape
([`JsonSecurityErrorHandlers`](../backend/src/main/java/com/assistant/config/JsonSecurityErrorHandlers.java)).

## Checklist

The assignment's list, in order. Run it against a live backend with
[`scripts/error-checklist.sh`](../scripts/error-checklist.sh) (bash + curl, see below); the same
cases are automated in the tests named in the last column.

| # | Scenario | Trigger | Status | `error` |
|---|---|---|---|---|
| 1 | Not a PDF | text file named `Notes.pdf` (checked by the `%PDF-` header, not the name) | 415 | `INVALID_FILE_TYPE` |
| 1 | Corrupt PDF | `%PDF-` header, unreadable body | 400 | `INVALID_PDF` |
| 1 | Empty file | 0 bytes | 400 | `EMPTY_FILE` |
| 1 | No file in the upload | multipart request without a `file` part | 400 | `FILE_REQUIRED` |
| 2 | Too many pages | 21-page PDF (limit 20) | 400 | `PAGE_LIMIT_EXCEEDED` |
| 2 | File too large | 11 MB (limit 10 MB) | 413 | `FILE_TOO_LARGE` |
| 2 | File far too large | 26 MB (over the 25 MB transport cap; rejected before it is read) | 413 | `FILE_TOO_LARGE` |
| 2 | Too many documents | 11th document (limit 10, enforced under a row lock) | 409 | `DOCUMENT_LIMIT_EXCEEDED` |
| 3 | Unknown assistant token | `POST /api/ask` with a made-up or replaced token | 401 | `INVALID_ASSISTANT_TOKEN` |
| 3 | Missing assistant token | `POST /api/ask` without `assistantToken` | 401 | `INVALID_ASSISTANT_TOKEN` |
| 3 | Assistant token on the dashboard | `Authorization: Bearer <assistant token>` on `/api/dashboard/**` | 401 | `UNAUTHORIZED` |
| 4 | Empty question | `""`, whitespace only, or missing | 400 | `EMPTY_QUESTION` |
| 4 | Question too long | over 1000 characters | 400 | `QUESTION_TOO_LONG` |
| 4 | Unreadable body | not JSON, or no body | 400 | `MALFORMED_REQUEST` |
| 5 | **No relevant knowledge** | a question the documents don't cover | **200** | none: `"outcome": "NOT_IN_KNOWLEDGE_BASE"` |
| 6 | Bedrock failure on a question | Claude or Titan throttled, 5xx, timed out, access denied, wrong model ID | 503 | `LLM_UNAVAILABLE` |
| 7 | A decision rule fails | a rule throws | 200 | none: that decision has `"status": "ERROR"`, the others are decided, the answer is still written |
| 8 | Processing fails mid-upload | embedding call fails, no text layer, extraction error | 201 | none: document `"status": "FAILED"` with `errorMessage` |
| 8 | Server dies mid-processing | document left `PROCESSING` | — | marked `FAILED` with a reason after 15 minutes |

Also in the same shape:

| Scenario | Status | `error` |
|---|---|---|
| Dashboard call without a JWT, or an invalid/expired one | 401 | `UNAUTHORIZED` |
| Wrong email or password | 401 | `INVALID_CREDENTIALS` |
| Registration with an email already in use | 409 | `EMAIL_ALREADY_REGISTERED` |
| Invalid registration fields | 400 | `VALIDATION_FAILED` (message lists each field) |
| Another organization's document (or one that doesn't exist) | 404 | `DOCUMENT_NOT_FOUND` (the two are indistinguishable) |
| Document ID that is not a UUID | 400 | `INVALID_PARAMETER` |
| Usage `questions` filter that isn't `ALL`, `ANSWERED` or `UNANSWERED`, or a `limit` outside 1–100 | 400 | `INVALID_PARAMETER` |
| JSON sent to the upload endpoint | 415 | `UNSUPPORTED_MEDIA_TYPE` |
| Unknown endpoint under `/api/auth`, `/api/public` | 404 | `NOT_FOUND` |
| Any other path outside the API's routes | 401 | `UNAUTHORIZED` (denied by default) |
| Wrong HTTP method | 405 | `METHOD_NOT_ALLOWED` |
| Bedrock embedding failure outside `/api/ask` (retrieval preview) | 503 | `AI_SERVICE_UNAVAILABLE` |
| Database unreachable (e.g. Neon did not wake up in time) | 503 | `SERVICE_UNAVAILABLE` |
| Anything unexpected | 500 | `INTERNAL_ERROR` |

### Automated coverage

| Test | What it proves |
|---|---|
| `ErrorHandlingChecklistIntegrationTest` | Items 1–8 through the real app (MockMvc, real PDF parsing and Postgres, offline AI fakes): status, code, and that the body has exactly `error` and `message`. Item 7 breaks the `policy_category` rule inside the running app and checks the other two decisions and the answer still come back. Item 8 includes the stale-`PROCESSING` sweeper. |
| `BedrockFaultsIntegrationTest` | Item 6 with the **real AWS SDK client** (production retry and timeout settings) talking to a local stub of the Bedrock API that injects faults: throttled once → retried, answered; throttled/5xx twice → 503 after exactly 2 attempts; access denied → not retried, 503, no AWS detail in the body; an attempt slower than the attempt timeout → abandoned and retried; Titan failing on the question → 503 and Claude never called; Titan failing during upload → `FAILED` with a reason. |
| `GlobalExceptionHandlerTest` | Exceptions carrying real-looking internals (ARNs, account IDs, request IDs, a Neon host, Hikari pool messages, SQL) come out as generic 503/500 bodies with none of that text. |
| `DocumentUploadIntegrationTest`, `AssistantIntegrationTest`, `AuthAndTenantIsolationIntegrationTest`, `AskPipelineIntegrationTest` | The same codes in their feature context (limits leave nothing behind, regenerated tokens stop working, failures are audited as `FAILED` in `qa_log`). |

## Bedrock failures (item 6)

- **Retry:** the AWS SDK's standard retry strategy with `maxAttempts(2)`: one retry, with
  exponential backoff and jitter, for transient errors only: throttling (429
  `ThrottlingException`), 5xx, and attempts that time out. Permanent errors (403
  `AccessDeniedException`, an invalid security token, a wrong model ID) are not retried.
- **Timeouts:** one attempt may take up to `BEDROCK_ATTEMPT_TIMEOUT` (default 60 s); the whole
  call, retry and backoff included, up to `BEDROCK_CALL_TIMEOUT` (default 130 s).
- **What the visitor sees:** `503 LLM_UNAVAILABLE` for any Bedrock failure while answering,
  including the Titan call that embeds the question: from the visitor's side it is all "the
  assistant is unavailable". The question is still audited (`qa_log.outcome = FAILED`,
  `usage_events` `UNABLE_TO_ANSWER`).
- **When the answer is streamed** (`/api/ask/stream`): a failure before the stream starts is the
  same JSON error. After that the HTTP status is already 200, so the failure arrives as an
  `error` event with the same body, and the page and widget replace the half-written answer with
  its message. A model call that fails after text was shown isn't retried, because the visitor
  would see the text twice.
- **What the log shows:** the full SDK exception, e.g.
  `Bedrock decomposition call to … failed: User: arn:aws:iam::… is not authorized to perform:
  bedrock:InvokeModel … (Service: BedrockRuntime, Status Code: 403, Request ID: …) (SDK Attempt
  Count: 1)`.

## Decision-rule failures (item 7)

Each requested decision runs separately (its own Easy Rules `Facts`, its own thread, a 2 s
guard). A rule whose condition or action throws makes **that** decision
`"status": "ERROR"` ("The rule could not be evaluated (…)") and is logged with its stack
trace; the other decisions are unaffected, and the answer is generated from the partial results.

## Document-processing failures (item 8)

Validation (type, size, pages, count) happens before anything is stored, so a rejected upload
leaves nothing behind. Once a document is accepted, every failure ends in `FAILED` with a
stored reason shown in the dashboard; it never stays `PROCESSING`:

| Cause | Stored reason |
|---|---|
| No text layer (scanned PDF) | No extractable text was found in this PDF. Scanned or image-only PDFs aren't supported (no OCR). |
| Text extraction error | Text could not be extracted from this PDF. |
| Embedding call fails (after its retry) | The embedding service is unavailable or rejected the request. Retry once it is available again. |
| Anything else | Processing failed due to an unexpected error. Retry, or delete the document and upload it again. |
| Server stopped mid-processing (sweeper, every 5 min, after 15 min) | Processing was interrupted (the server restarted). Retry to process it again. |

### Retrying a failed document

`POST /api/dashboard/documents/{id}/retry` (the **Retry** button on a `FAILED` row) processes the
PDF stored at upload again: old chunks are removed, the document goes back to `PROCESSING`, and
the request returns `READY` or `FAILED` with a fresh reason, exactly like an upload. The sweeper
measures its 15 minutes from the latest attempt (`processing_started_at`), so a retry of an old
document is not failed at once.

| Case | Status | Code |
|---|---|---|
| The document is not `FAILED` (it is `READY` or still `PROCESSING`) | 409 | `DOCUMENT_NOT_FAILED` |
| Its stored PDF is gone | 409 | `DOCUMENT_FILE_MISSING` (delete it and upload again) |
| Another organization's document, or none | 404 | `DOCUMENT_NOT_FOUND` |

Uploads that never reached the server, or got a 5xx, 408 or 429, can be retried from the upload
list in the browser. A file the server rejected (type, size, pages, limit) can't: it needs a
different file.

## Running the checklist by hand

With the backend running (`./mvnw spring-boot:run`, or `./mvnw spring-boot:test-run` for the
offline fakes):

```bash
scripts/error-checklist.sh
```

It registers a throwaway organization, runs every externally reachable case above, checks
status, code and shape, prints one PASS/FAIL line per case, and deletes the documents it
uploaded (the organization stays; there is no delete-organization endpoint). With real Bedrock
it makes about 11 Titan calls and 2 to 4 Claude calls.

To see items 6 and 8 fail for real, restart the backend with model IDs that don't exist and run
the failure mode:

```bash
BEDROCK_EMBEDDING_MODEL_ID=not-a-model BEDROCK_LLM_MODEL_ID=not-a-model ./mvnw spring-boot:run
```

```bash
scripts/error-checklist.sh --bedrock-down
```

Result against this repository (offline fakes, then the real AWS SDK with invalid
credentials):

```text
1. Invalid or corrupt PDF upload
  PASS  Text file named .pdf                                       415 INVALID_FILE_TYPE
  PASS  Corrupt PDF (valid header, broken body)                    400 INVALID_PDF
  PASS  Empty file                                                 400 EMPTY_FILE
  PASS  Multipart request without a file part                      400 FILE_REQUIRED
2. Document count / page count / file size limits
  PASS  21-page PDF                                                400 PAGE_LIMIT_EXCEEDED
  PASS  11 MB file (over the 10 MB limit)                          413 FILE_TOO_LARGE
  PASS  26 MB file (over the 25 MB transport cap)                  413 FILE_TOO_LARGE
  PASS  11th document                                              409 DOCUMENT_LIMIT_EXCEEDED
3. Invalid or unknown assistant token
  PASS  Unknown assistant token                                    401 INVALID_ASSISTANT_TOKEN
  PASS  Missing assistant token                                    401 INVALID_ASSISTANT_TOKEN
  PASS  Assistant token used on the dashboard API                  401 UNAUTHORIZED
4. Empty question
  PASS  Empty question                                             400 EMPTY_QUESTION
  PASS  Whitespace-only question                                   400 EMPTY_QUESTION
  PASS  Question over 1000 characters                              400 QUESTION_TOO_LONG
  PASS  Body that is not JSON                                      400 MALFORMED_REQUEST
5. No relevant knowledge (a normal answer, not an error)
  PASS  Question the documents can't answer                        200 "outcome":"NOT_IN_KNOWLEDGE_BASE"
6. Bedrock / LLM: healthy path (run --bedrock-down for the failure)
  PASS  Question the documents answer                              200 "outcome":"ANSWERED"
9. Everything else uses the same shape
  PASS  Dashboard without a token                                  401 UNAUTHORIZED
  PASS  Dashboard with a garbage token                             401 UNAUTHORIZED
  PASS  Wrong password                                             401 INVALID_CREDENTIALS
  PASS  Invalid registration                                       400 VALIDATION_FAILED
  PASS  Unknown endpoint                                           404 NOT_FOUND
  PASS  Wrong HTTP method                                          405 METHOD_NOT_ALLOWED
  PASS  JSON sent to the upload endpoint                           415 UNSUPPORTED_MEDIA_TYPE
  PASS  Document ID that is not a UUID                             400 INVALID_PARAMETER
  PASS  Another organization's (or no) document                    404 DOCUMENT_NOT_FOUND
26 passed, 0 failed.

6. Bedrock / LLM failure
  PASS  Question while Bedrock is failing                          503 LLM_UNAVAILABLE
8. Document-processing failure
  PASS  Upload while embeddings fail ends FAILED with a reason     201 FAILED
2 passed, 0 failed.
```

Item 7 (a failing rule) and the database-outage and throttling/timeout cases can't be triggered
from outside without changing code; the tests above cover them.
