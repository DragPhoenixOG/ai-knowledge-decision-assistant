#!/usr/bin/env bash
# Phase 10 manual check: hits each error case in docs/error-handling.md against a running
# backend and checks the HTTP status, the error code and the {"error","message"} shape.
#
#   scripts/error-checklist.sh [base-url]                 # default http://localhost:8080
#   scripts/error-checklist.sh --bedrock-down [base-url]  # backend started with broken model IDs
#
# Needs only bash and curl. It registers a throwaway organization (there is no endpoint to
# delete one) and deletes the documents it uploaded before exiting. With real Bedrock it
# makes ~11 Titan calls and up to 4 Claude calls.
set -uo pipefail

MODE=normal
if [[ "${1:-}" == "--bedrock-down" ]]; then
    MODE=bedrock-down
    shift
fi
BASE="${1:-http://localhost:8080}"
WORK="$(mktemp -d)"
JWT=""
DOC_IDS=()
PASSED=0
FAILED=0

cleanup() {
    for id in "${DOC_IDS[@]}"; do
        curl -s -o /dev/null -X DELETE -H "Authorization: Bearer $JWT" "$BASE/api/dashboard/documents/$id"
    done
    rm -rf "$WORK"
}
trap cleanup EXIT

# ---------------------------------------------------------------- helpers

# make_pdf FILE PAGES TEXT: a minimal valid PDF, one line of TEXT per page.
make_pdf() {
    local out=$1 pages=$2 text=$3 tmp="$WORK/building.pdf" kids="" i
    local -a offsets
    local count=$((3 + 2 * pages))
    printf '%%PDF-1.4\n' > "$tmp"
    add_object() {
        offsets[$1]=$(wc -c < "$tmp")
        printf '%d 0 obj\n%s\nendobj\n' "$1" "$2" >> "$tmp"
    }
    for ((i = 0; i < pages; i++)); do kids+="$((4 + 2 * i)) 0 R "; done
    add_object 1 "<< /Type /Catalog /Pages 2 0 R >>"
    add_object 2 "<< /Type /Pages /Kids [ ${kids}] /Count $pages >>"
    add_object 3 "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
    for ((i = 0; i < pages; i++)); do
        local stream="BT /F1 11 Tf 72 720 Td (${text} This is page $((i + 1)).) Tj ET"
        add_object $((4 + 2 * i)) "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R >> >> /Contents $((5 + 2 * i)) 0 R >>"
        add_object $((5 + 2 * i)) "<< /Length ${#stream} >>
stream
${stream}
endstream"
    done
    local xref
    xref=$(wc -c < "$tmp")
    {
        printf 'xref\n0 %d\n0000000000 65535 f \n' $((count + 1))
        for ((i = 1; i <= count; i++)); do printf '%010d 00000 n \n' "${offsets[$i]}"; done
        printf 'trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n' $((count + 1)) "$xref"
    } >> "$tmp"
    mv "$tmp" "$out"
}

# request ARGS...: runs curl, sets STATUS and BODY.
request() {
    STATUS=$(curl -s -o "$WORK/body" -w '%{http_code}' "$@")
    BODY=$(cat "$WORK/body")
}

report() { # ok? label detail
    if [[ $1 == yes ]]; then
        PASSED=$((PASSED + 1)); printf '  PASS  %-58s %s\n' "$2" "$3"
    else
        FAILED=$((FAILED + 1)); printf '  FAIL  %-58s %s\n' "$2" "$3"
        printf '        body: %s\n' "${BODY:0:300}"
    fi
}

# expect_error LABEL STATUS CODE CURL-ARGS...: status, code, and exactly {"error","message"}.
expect_error() {
    local label=$1 want_status=$2 want_code=$3
    shift 3
    request "$@"
    local shape='^\{"error":"([A-Z_]+)","message":"([^"\\]|\\.)+"\}$'
    local ok=no
    if [[ $STATUS == "$want_status" && $BODY =~ $shape && ${BASH_REMATCH[1]} == "$want_code" ]]; then ok=yes; fi
    report $ok "$label" "$STATUS ${BASH_REMATCH[1]:-?}"
}

# expect_body LABEL STATUS SUBSTRING CURL-ARGS...: a non-error response containing SUBSTRING.
expect_body() {
    local label=$1 want_status=$2 needle=$3
    shift 3
    request "$@"
    local ok=no
    if [[ $STATUS == "$want_status" && $BODY == *"$needle"* && $BODY != *'"error":'* ]]; then ok=yes; fi
    report $ok "$label" "$STATUS $needle"
}

json_field() { # FIELD: first string value of FIELD in BODY
    [[ $BODY =~ \"$1\":\"([^\"]*)\" ]] && printf '%s' "${BASH_REMATCH[1]}"
}

upload() { # FILE [CONTENT-TYPE]
    request -X POST -H "Authorization: Bearer $JWT" -F "file=@$1;type=${2:-application/pdf}" "$BASE/api/dashboard/documents"
    local id
    id=$(json_field id)
    if [[ -n $id ]]; then DOC_IDS+=("$id"); fi
}

ask() { # JSON-BODY
    printf '%s' "$1" > "$WORK/ask.json"
    printf -- '-X POST -H Content-Type:application/json --data-binary @%s %s/api/ask' "$WORK/ask.json" "$BASE"
}

# ---------------------------------------------------------------- setup

echo "Error-handling checklist against $BASE ($MODE)"
request "$BASE/actuator/health"
if [[ $STATUS != 200 ]]; then
    echo "The backend is not reachable at $BASE (got '$STATUS')." >&2
    exit 2
fi

request -X POST -H 'Content-Type: application/json' "$BASE/api/auth/register" \
    -d "{\"organizationName\":\"Error Checklist $(date +%s)\",\"email\":\"error-checklist-$(date +%s)-$RANDOM@example.test\",\"password\":\"error-checklist-password\"}"
JWT=$(json_field accessToken)
request -H "Authorization: Bearer $JWT" "$BASE/api/dashboard/assistant"
TOKEN=$(json_field token)
if [[ -z $JWT || -z $TOKEN ]]; then
    echo "Could not register a test organization: $BODY" >&2
    exit 2
fi

ATTENDANCE="Attendance Policy. Students must attend at least 75 percent of lectures in every course."
make_pdf "$WORK/Attendance_Policy.pdf" 1 "$ATTENDANCE"
QUESTION='{"assistantToken":"'"$TOKEN"'","question":"What is the attendance policy?"}'

if [[ $MODE == bedrock-down ]]; then
    echo
    echo "6. Bedrock / LLM failure"
    # shellcheck disable=SC2046
    expect_error "Question while Bedrock is failing" 503 LLM_UNAVAILABLE $(ask "$QUESTION")
    echo
    echo "8. Document-processing failure"
    upload "$WORK/Attendance_Policy.pdf"
    reason=$(json_field errorMessage)
    ok=no; [[ $STATUS == 201 && $(json_field status) == FAILED && -n $reason ]] && ok=yes
    report $ok "Upload while embeddings fail ends FAILED with a reason" "$STATUS $(json_field status)"
    echo
    echo "$PASSED passed, $FAILED failed."
    [[ $FAILED == 0 ]]
    exit
fi

upload "$WORK/Attendance_Policy.pdf"
if [[ $STATUS != 201 || $(json_field status) != READY ]]; then
    echo "Uploading a valid PDF did not reach READY ($STATUS): $BODY" >&2
    echo "Is Bedrock reachable? Use --bedrock-down to run the failure checks instead." >&2
    exit 2
fi

# ---------------------------------------------------------------- checks

echo
echo "1. Invalid or corrupt PDF upload"
printf 'Just some notes, not a PDF.\n' > "$WORK/Notes.pdf"
printf '%%PDF-1.7\nthis is not a valid PDF body\n' > "$WORK/Broken.pdf"
: > "$WORK/Empty.pdf"
expect_error "Text file named .pdf" 415 INVALID_FILE_TYPE \
    -X POST -H "Authorization: Bearer $JWT" -F "file=@$WORK/Notes.pdf;type=application/pdf" "$BASE/api/dashboard/documents"
expect_error "Corrupt PDF (valid header, broken body)" 400 INVALID_PDF \
    -X POST -H "Authorization: Bearer $JWT" -F "file=@$WORK/Broken.pdf;type=application/pdf" "$BASE/api/dashboard/documents"
expect_error "Empty file" 400 EMPTY_FILE \
    -X POST -H "Authorization: Bearer $JWT" -F "file=@$WORK/Empty.pdf;type=application/pdf" "$BASE/api/dashboard/documents"
expect_error "Multipart request without a file part" 400 FILE_REQUIRED \
    -X POST -H "Authorization: Bearer $JWT" -F "note=hello" "$BASE/api/dashboard/documents"

echo
echo "2. Document count / page count / file size limits"
make_pdf "$WORK/Too_Long.pdf" 21 "A long handbook."
{ printf '%%PDF-1.7\n'; head -c $((11 * 1024 * 1024)) /dev/zero; } > "$WORK/Big_11MB.pdf"
{ printf '%%PDF-1.7\n'; head -c $((26 * 1024 * 1024)) /dev/zero; } > "$WORK/Big_26MB.pdf"
expect_error "21-page PDF" 400 PAGE_LIMIT_EXCEEDED \
    -X POST -H "Authorization: Bearer $JWT" -F "file=@$WORK/Too_Long.pdf;type=application/pdf" "$BASE/api/dashboard/documents"
expect_error "11 MB file (over the 10 MB limit)" 413 FILE_TOO_LARGE \
    -X POST -H "Authorization: Bearer $JWT" -F "file=@$WORK/Big_11MB.pdf;type=application/pdf" "$BASE/api/dashboard/documents"
expect_error "26 MB file (over the 25 MB transport cap)" 413 FILE_TOO_LARGE \
    -X POST -H "Authorization: Bearer $JWT" -F "file=@$WORK/Big_26MB.pdf;type=application/pdf" "$BASE/api/dashboard/documents"
make_pdf "$WORK/Short.pdf" 1 "A short policy."
for i in $(seq 2 10); do
    upload "$WORK/Short.pdf"
done
expect_error "11th document" 409 DOCUMENT_LIMIT_EXCEEDED \
    -X POST -H "Authorization: Bearer $JWT" -F "file=@$WORK/Short.pdf;type=application/pdf" "$BASE/api/dashboard/documents"

echo
echo "3. Invalid or unknown assistant token"
# shellcheck disable=SC2046
expect_error "Unknown assistant token" 401 INVALID_ASSISTANT_TOKEN \
    $(ask '{"assistantToken":"not-a-real-token","question":"What is the attendance policy?"}')
# shellcheck disable=SC2046
expect_error "Missing assistant token" 401 INVALID_ASSISTANT_TOKEN \
    $(ask '{"question":"What is the attendance policy?"}')
expect_error "Assistant token used on the dashboard API" 401 UNAUTHORIZED \
    -H "Authorization: Bearer $TOKEN" "$BASE/api/dashboard/documents"

echo
echo "4. Empty question"
# shellcheck disable=SC2046
expect_error "Empty question" 400 EMPTY_QUESTION $(ask '{"assistantToken":"'"$TOKEN"'","question":""}')
# shellcheck disable=SC2046
expect_error "Whitespace-only question" 400 EMPTY_QUESTION $(ask '{"assistantToken":"'"$TOKEN"'","question":"   "}')
# shellcheck disable=SC2046
expect_error "Question over 1000 characters" 400 QUESTION_TOO_LONG \
    $(ask '{"assistantToken":"'"$TOKEN"'","question":"'"$(printf 'a%.0s' $(seq 1 1001))"'"}')
# shellcheck disable=SC2046
expect_error "Body that is not JSON" 400 MALFORMED_REQUEST $(ask '{"question": ')

echo
echo "5. No relevant knowledge (a normal answer, not an error)"
# shellcheck disable=SC2046
expect_body "Question the documents can't answer" 200 '"outcome":"NOT_IN_KNOWLEDGE_BASE"' \
    $(ask '{"assistantToken":"'"$TOKEN"'","question":"Which bus route goes to the airport?"}')

echo
echo "6. Bedrock / LLM: healthy path (run --bedrock-down for the failure)"
# shellcheck disable=SC2046
expect_body "Question the documents answer" 200 '"outcome":"ANSWERED"' $(ask "$QUESTION")

echo
echo "9. Everything else uses the same shape"
expect_error "Dashboard without a token" 401 UNAUTHORIZED "$BASE/api/dashboard/documents"
expect_error "Dashboard with a garbage token" 401 UNAUTHORIZED \
    -H "Authorization: Bearer not.a.jwt" "$BASE/api/dashboard/documents"
expect_error "Wrong password" 401 INVALID_CREDENTIALS -X POST -H 'Content-Type: application/json' \
    -d '{"email":"nobody@example.test","password":"wrong-password"}' "$BASE/api/auth/login"
expect_error "Invalid registration" 400 VALIDATION_FAILED -X POST -H 'Content-Type: application/json' \
    -d '{"organizationName":"","email":"not-an-email","password":"short"}' "$BASE/api/auth/register"
expect_error "Unknown endpoint" 404 NOT_FOUND "$BASE/api/auth/no-such-endpoint"
expect_error "Wrong HTTP method" 405 METHOD_NOT_ALLOWED -X PUT -H 'Content-Type: application/json' -d '{}' "$BASE/api/ask"
expect_error "JSON sent to the upload endpoint" 415 UNSUPPORTED_MEDIA_TYPE -X POST \
    -H "Authorization: Bearer $JWT" -H 'Content-Type: application/json' -d '{}' "$BASE/api/dashboard/documents"
expect_error "Document ID that is not a UUID" 400 INVALID_PARAMETER -X DELETE \
    -H "Authorization: Bearer $JWT" "$BASE/api/dashboard/documents/not-a-uuid"
expect_error "Another organization's (or no) document" 404 DOCUMENT_NOT_FOUND -X DELETE \
    -H "Authorization: Bearer $JWT" "$BASE/api/dashboard/documents/00000000-0000-0000-0000-000000000000"

echo
echo "Not reachable from outside (covered by tests): 7. a failing decision rule"
echo "(ErrorHandlingChecklistIntegrationTest), Bedrock throttling/timeouts/access denied"
echo "(BedrockFaultsIntegrationTest), database outage (GlobalExceptionHandlerTest)."
echo
echo "$PASSED passed, $FAILED failed."
[[ $FAILED == 0 ]]
