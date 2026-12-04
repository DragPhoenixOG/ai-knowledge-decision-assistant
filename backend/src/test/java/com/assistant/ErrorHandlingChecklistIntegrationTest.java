package com.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.assistant.auth.AuthDtos.AuthResponse;
import com.assistant.auth.AuthDtos.RegisterRequest;
import com.assistant.auth.AuthService;
import com.assistant.decision.PolicyCategoryRule;
import com.assistant.knowledgebase.StaleProcessingSweeper;
import com.assistant.support.FakeAiConfig;
import com.assistant.support.FakeEmbeddingClient;
import com.assistant.support.FakeLlmClient;
import com.assistant.support.TestPdfs;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.OrganizationRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.jeasy.rules.api.Rules;
import org.jeasy.rules.core.RuleBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Phase 10 acceptance: the error-handling checklist from the spec, one test per item, in the
 * spec's order (docs/error-handling.md is the same list with curl commands). Every error must
 * be {"error": CODE, "message": text} and nothing else, with a sane HTTP status; "no relevant
 * knowledge" must be a normal 200 answer, not an error.
 *
 * <p>Bedrock is the offline fakes here. The real SDK's retry, timeout and auth-error behaviour
 * is covered by {@code BedrockFaultsIntegrationTest}; leaks of AWS or database detail by
 * {@code GlobalExceptionHandlerTest}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeAiConfig.class)
class ErrorHandlingChecklistIntegrationTest {

    private static final Path STORAGE_ROOT = createTempDir();

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", STORAGE_ROOT::toString);
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private AuthService authService;
    @Autowired private AssistantService assistantService;
    @Autowired private OrganizationRepository organizations;
    @Autowired private FakeEmbeddingClient fakeEmbeddings;
    @Autowired private FakeLlmClient fakeLlm;
    @Autowired private StaleProcessingSweeper staleProcessingSweeper;
    @Autowired private JdbcTemplate jdbc;
    @MockitoSpyBean private PolicyCategoryRule policyCategory;

    private final List<UUID> createdOrgs = new ArrayList<>();
    private AuthResponse org;
    private String assistantToken;

    @BeforeEach
    void organization() {
        fakeEmbeddings.setFailing(false);
        fakeLlm.reset();
        org = register("Acme University");
        assistantToken = assistantService.getForOrganization(org.organization().id()).token();
    }

    @AfterEach
    void cleanUp() {
        fakeEmbeddings.setFailing(false);
        fakeLlm.reset();
        organizations.deleteAllById(createdOrgs);
    }

    // 1. Invalid or corrupt PDF upload --------------------------------------------------------

    @Test
    void invalidOrCorruptPdfUploadsAreRejectedAndLeaveNothingBehind() throws Exception {
        expectError(upload("Notes.pdf", "Just some text, not a PDF.".getBytes(StandardCharsets.UTF_8)),
            415, "INVALID_FILE_TYPE");
        expectError(upload("Broken.pdf", "%PDF-1.7\nthis is not a valid PDF body".getBytes(StandardCharsets.US_ASCII)),
            400, "INVALID_PDF");
        expectError(upload("Empty.pdf", new byte[0]), 400, "EMPTY_FILE");
        expectError(mvc.perform(multipart("/api/dashboard/documents").header(HttpHeaders.AUTHORIZATION, bearer())),
            400, "FILE_REQUIRED");

        mvc.perform(get("/api/dashboard/documents").header(HttpHeaders.AUTHORIZATION, bearer()))
            .andExpect(jsonPath("$.documents.length()").value(0));
    }

    // 2. Document count, page count and file size limits -------------------------------------

    @Test
    void eachLimitHasItsOwnCodeAndSaysWhatTheLimitIs() throws Exception {
        expectError(upload("Too_Long.pdf", TestPdfs.pdfWithPages(21)), 400, "PAGE_LIMIT_EXCEEDED")
            .andExpect(jsonPath("$.message").value("PDF has 21 pages; maximum is 20."));

        byte[] oversized = new byte[10 * 1024 * 1024 + 1];
        System.arraycopy("%PDF-1.7".getBytes(StandardCharsets.US_ASCII), 0, oversized, 0, 8);
        expectError(upload("Huge.pdf", oversized), 413, "FILE_TOO_LARGE")
            .andExpect(jsonPath("$.message").value(Matchers.containsString("10 MB")));

        byte[] pdf = TestPdfs.pdf(List.of("A short policy."));
        for (int i = 1; i <= 10; i++) {
            upload("Doc_" + i + ".pdf", pdf).andExpect(status().isCreated());
        }
        expectError(upload("Doc_11.pdf", pdf), 409, "DOCUMENT_LIMIT_EXCEEDED")
            .andExpect(jsonPath("$.message").value(Matchers.containsString("10")));
    }

    // 3. Invalid or unknown assistant token ---------------------------------------------------

    @Test
    void unknownOrMissingAssistantTokenIs401AndTheTokenOpensNoDashboardEndpoint() throws Exception {
        expectError(ask("not-a-real-token", "What is the attendance policy?"), 401, "INVALID_ASSISTANT_TOKEN");
        expectError(ask(null, "What is the attendance policy?"), 401, "INVALID_ASSISTANT_TOKEN");
        expectError(ask("x".repeat(500), "What is the attendance policy?"), 401, "INVALID_ASSISTANT_TOKEN");

        // A valid assistant token is not a dashboard credential.
        expectError(mvc.perform(get("/api/dashboard/documents")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + assistantToken)), 401, "UNAUTHORIZED");
    }

    // 4. Empty question (and other unusable /api/ask bodies) ----------------------------------

    @Test
    void emptyTooLongOrUnreadableQuestionsAre400() throws Exception {
        expectError(ask(assistantToken, ""), 400, "EMPTY_QUESTION");
        expectError(ask(assistantToken, "  \n\t "), 400, "EMPTY_QUESTION");
        expectError(ask(assistantToken, null), 400, "EMPTY_QUESTION");
        expectError(ask(assistantToken, "a".repeat(1001)), 400, "QUESTION_TOO_LONG");
        expectError(mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON).content("{\"question\": ")),
            400, "MALFORMED_REQUEST");
        expectError(mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)), 400, "MALFORMED_REQUEST");
        expectError(mvc.perform(post("/api/ask").contentType(MediaType.TEXT_PLAIN).content("hello")),
            415, "UNSUPPORTED_MEDIA_TYPE");

        assertThat(fakeLlm.understandCalls()).isZero();
    }

    // 5. No relevant knowledge: a normal 200 answer, not an error -----------------------------

    @Test
    void noRelevantKnowledgeIsA200AnswerWithNoErrorField() throws Exception {
        uploadAttendancePolicy();

        ask(assistantToken, "How many days of annual leave does an employee receive?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.error").doesNotExist())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("couldn't find the answer")))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("Acme University")))
            .andExpect(jsonPath("$.references").isEmpty());

        // An organization with no documents at all gets the same answer, not an error.
        AuthResponse empty = register("Empty Org");
        String emptyToken = assistantService.getForOrganization(empty.organization().id()).token();
        ask(emptyToken, "What is the attendance policy?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"));
    }

    // 6. Bedrock / LLM failure ----------------------------------------------------------------

    @Test
    void llmOrEmbeddingFailureOnAQuestionIs503LlmUnavailable() throws Exception {
        uploadAttendancePolicy();

        fakeLlm.setFailing(true);
        expectError(ask(assistantToken, "What is the attendance policy?"), 503, "LLM_UNAVAILABLE")
            .andExpect(jsonPath("$.message").value("The assistant is temporarily unavailable. Please try again in a moment."));
        fakeLlm.reset();

        // Embedding the question is part of answering it: same code for the visitor.
        fakeEmbeddings.setFailing(true);
        expectError(ask(assistantToken, "What is the attendance policy?"), 503, "LLM_UNAVAILABLE");
        assertThat(fakeLlm.understandCalls()).as("the LLM is never reached").isZero();
    }

    // 7. Decision-model (Easy Rules) failure --------------------------------------------------

    @Test
    void oneFailingRuleIsReportedAsAnErrorAndTheOtherDecisionsStillAnswer() throws Exception {
        upload("Scholarship_Rules.pdf", TestPdfs.pdf(List.of(
            "Merit Scholarship. Students in year 2 or above with a GPA of 7.5 or higher on the 10-point scale "
                + "are eligible for the Merit Scholarship. It cannot be combined with the Sports Scholarship.")))
            .andExpect(status().isCreated());
        Rules broken = new Rules(new RuleBuilder()
            .name("policy_category.broken").priority(0)
            .when(facts -> { throw new IllegalStateException("bug in a rule"); })
            .then(facts -> { })
            .build());
        doReturn(broken).when(policyCategory).rules();

        ask(assistantToken, "I'm a 3rd year student with a GPA of 8.2 and I already have a sports scholarship. "
                + "Am I eligible for the merit scholarship, and what are my chances?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.decisionsUsed.length()").value(3))
            .andExpect(jsonPath("$.decisionsUsed[0].name").value("merit_eligibility"))
            .andExpect(jsonPath("$.decisionsUsed[0].status").value("DECIDED"))
            .andExpect(jsonPath("$.decisionsUsed[0].value").value(false))
            .andExpect(jsonPath("$.decisionsUsed[1].name").value("policy_category"))
            .andExpect(jsonPath("$.decisionsUsed[1].status").value("ERROR"))
            .andExpect(jsonPath("$.decisionsUsed[1].value").doesNotExist())
            .andExpect(jsonPath("$.decisionsUsed[1].reason").value(Matchers.startsWith("The rule could not be evaluated")))
            .andExpect(jsonPath("$.decisionsUsed[2].name").value("scholarship_strength"))
            .andExpect(jsonPath("$.decisionsUsed[2].status").value("DECIDED"))
            .andExpect(jsonPath("$.decisionsUsed[2].value").value(66))
            .andExpect(jsonPath("$.answer").value(Matchers.not(Matchers.containsString("bug in a rule"))));
        assertThat(fakeLlm.answerDecisions()).as("the answer is still written, from partial results")
            .contains(List.of("merit_eligibility", "policy_category", "scholarship_strength"));
    }

    // 8. Document-processing failure ----------------------------------------------------------

    @Test
    void processingFailuresEndInFailedWithAStoredReasonNeverStuckInProcessing() throws Exception {
        // Embedding fails mid-upload.
        fakeEmbeddings.setFailing(true);
        upload("Expense_Policy.pdf", TestPdfs.pdfWithPages(2))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("FAILED"))
            .andExpect(jsonPath("$.errorMessage").value(Matchers.startsWith("The embedding service")));
        fakeEmbeddings.setFailing(false);

        // Extraction finds no text (a scanned PDF).
        upload("Scanned.pdf", TestPdfs.pdf(List.of("")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("FAILED"))
            .andExpect(jsonPath("$.errorMessage").value(Matchers.startsWith("No extractable text")));

        // The server died mid-processing: the sweeper fails it once it is stale.
        UUID stuck = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO documents (id, organization_id, filename, page_count, size_bytes, status, uploaded_at,
                                   processing_started_at)
            VALUES (?, ?, 'Interrupted.pdf', 3, 1234, 'PROCESSING', now() - interval '1 hour', now() - interval '1 hour')""",
            stuck, org.organization().id());
        staleProcessingSweeper.failStaleDocuments();

        mvc.perform(get("/api/dashboard/documents").header(HttpHeaders.AUTHORIZATION, bearer()))
            .andExpect(jsonPath("$.documents.length()").value(3))
            .andExpect(jsonPath("$.documents[*].status").value(Matchers.everyItem(Matchers.is("FAILED"))))
            .andExpect(jsonPath("$.documents[?(@.filename == 'Interrupted.pdf')].errorMessage")
                .value(Matchers.contains(Matchers.startsWith("Processing was interrupted"))));
    }

    // 9. Everything else uses the same shape --------------------------------------------------

    @Test
    void authenticationRoutingAndMethodErrorsUseTheSameShape() throws Exception {
        expectError(mvc.perform(get("/api/dashboard/documents")), 401, "UNAUTHORIZED");
        expectError(mvc.perform(get("/api/dashboard/documents")
            .header(HttpHeaders.AUTHORIZATION, "Bearer not.a.jwt")), 401, "UNAUTHORIZED");
        expectError(mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\": \"nobody@example.test\", \"password\": \"wrong-password\"}")), 401, "INVALID_CREDENTIALS");
        expectError(mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content("{\"organizationName\": \"\", \"email\": \"not-an-email\", \"password\": \"short\"}")),
            400, "VALIDATION_FAILED");
        expectError(mvc.perform(get("/api/auth/no-such-endpoint")), 404, "NOT_FOUND");
        expectError(mvc.perform(put("/api/ask").contentType(MediaType.APPLICATION_JSON).content("{}")),
            405, "METHOD_NOT_ALLOWED");
        // Outside the listed routes everything is denied; the JWT is only read on /api/dashboard/**.
        expectError(mvc.perform(get("/api/no-such-area").header(HttpHeaders.AUTHORIZATION, bearer())),
            401, "UNAUTHORIZED");
        expectError(mvc.perform(delete("/api/dashboard/documents/not-a-uuid").header(HttpHeaders.AUTHORIZATION, bearer())),
            400, "INVALID_PARAMETER");
    }

    // ---------------------------------------------------------------- helpers

    /** The status, the code, a non-empty message, and no other field. */
    private ResultActions expectError(ResultActions result, int httpStatus, String code) throws Exception {
        MvcResult response = result
            .andExpect(status().is(httpStatus))
            .andExpect(jsonPath("$.error").value(code))
            .andReturn();
        assertThat(response.getResponse().getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        JsonNode body = json.readTree(response.getResponse().getContentAsString());
        assertThat(body.properties()).extracting(Map.Entry::getKey).as(code).containsExactly("error", "message");
        assertThat(body.path("message").asText()).as(code).isNotBlank();
        return result;
    }

    private void uploadAttendancePolicy() throws Exception {
        upload("Attendance_Policy.pdf", TestPdfs.pdf(List.of(
            "Attendance Policy. Students must attend at least 75 percent of lectures in every course.")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("READY"));
    }

    private AuthResponse register(String name) {
        AuthResponse response = authService.register(new RegisterRequest(
            name, "errors-" + UUID.randomUUID() + "@example.test", "a-long-test-password"));
        createdOrgs.add(response.organization().id());
        return response;
    }

    private ResultActions upload(String filename, byte[] content) throws Exception {
        return mvc.perform(multipart("/api/dashboard/documents")
            .file(new MockMultipartFile("file", filename, "application/pdf", content))
            .header(HttpHeaders.AUTHORIZATION, bearer()));
    }

    private ResultActions ask(String token, String question) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assistantToken", token);
        body.put("question", question);
        return mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private String bearer() {
        return "Bearer " + org.accessToken();
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("error-checklist-test-storage");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
