package com.assistant.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.assistant.auth.AuthDtos.AuthResponse;
import com.assistant.auth.AuthDtos.RegisterRequest;
import com.assistant.auth.AuthService;
import com.assistant.config.AppProperties;
import com.assistant.config.BedrockConfig;
import com.assistant.knowledgebase.ChunkRepository;
import com.assistant.support.BedrockStub;
import com.assistant.support.BedrockStub.Fault;
import com.assistant.support.TestPdfs;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.OrganizationRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

/**
 * Phase 10: Bedrock failures, through the real code path. The production Titan and Claude
 * clients and the real AWS SDK client (same retry strategy and timeouts as production, built by
 * {@link BedrockConfig#configure}) talk to {@link BedrockStub}, a local HTTP server that plays
 * Bedrock and injects faults. So the retry counts and timeouts checked here are the SDK's real
 * behaviour, not a mock's.
 *
 * <p>The rule under test: a transient fault (throttling, 5xx, a slow attempt) is retried once
 * with backoff; after that, or straight away for a permanent one (access denied), the visitor
 * gets {@code 503 LLM_UNAVAILABLE} with a generic message, and nothing from AWS reaches them.
 *
 * <p>The two LLM calls run one after the other here ({@code app.ask.parallel-answer=false}): the
 * stub plays its faults in order and the tests count requests call by call, which concurrent
 * calls would make nondeterministic. The client's retry policy is the same either way.
 */
@SpringBootTest(properties = {
    "app.ask.parallel-answer=false",
    "app.bedrock.llm-model-id=test-claude",
    "app.bedrock.attempt-timeout=1s",
    "app.bedrock.call-timeout=10s",
    "app.aws.region=us-east-1",
    "app.aws.access-key-id=AKIATESTONLY00000000",
    "app.aws.secret-access-key=test-only-secret-access-key",
    "app.aws.session-token="
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BedrockFaultsIntegrationTest {

    private static final BedrockStub BEDROCK = BedrockStub.start();
    private static final Path STORAGE_ROOT = createTempDir();

    private static final String ACCOUNT_ID = "123456789012";
    private static final Fault THROTTLED = Fault.error(429, "ThrottlingException",
        "Too many requests, please wait before trying again.");
    private static final Fault SERVER_ERROR = Fault.error(500, "InternalServerException",
        "The server encountered an internal error while processing the request.");
    private static final Fault ACCESS_DENIED = Fault.error(403, "AccessDeniedException",
        "User: arn:aws:iam::" + ACCOUNT_ID + ":user/dev is not authorized to perform: bedrock:InvokeModel "
            + "on resource: arn:aws:bedrock:us-east-1::foundation-model/test-claude");
    private static final Fault SLOWER_THAN_THE_ATTEMPT_TIMEOUT = Fault.slow(2_500);

    private static final String LLM_UNAVAILABLE_MESSAGE =
        "The assistant is temporarily unavailable. Please try again in a moment.";

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", STORAGE_ROOT::toString);
    }

    /** The production client configuration, pointed at the stub instead of AWS. */
    @TestConfiguration(proxyBeanMethods = false)
    static class StubbedBedrock {

        @Bean
        @Primary
        BedrockRuntimeClient stubbedBedrockRuntimeClient(AppProperties props) {
            return BedrockConfig.configure(BedrockRuntimeClient.builder(), props)
                .endpointOverride(BEDROCK.uri())
                .build();
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private AuthService authService;
    @Autowired private AssistantService assistantService;
    @Autowired private OrganizationRepository organizations;
    @Autowired private QaLogRepository qaLogs;
    @Autowired private ChunkRepository chunks;

    private final List<UUID> createdOrgs = new ArrayList<>();
    private AuthResponse org;
    private String assistantToken;

    @BeforeEach
    void organizationWithOneReadyDocument() throws Exception {
        BEDROCK.reset();
        org = register("Acme University");
        assistantToken = assistantService.getForOrganization(org.organization().id()).token();
        upload("Attendance_Policy.pdf")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("READY"));
        assertThat(BEDROCK.titan().requests()).as("Titan calls for the upload").isPositive();
        BEDROCK.reset();
    }

    @AfterEach
    void cleanUp() {
        BEDROCK.reset();
        organizations.deleteAllById(createdOrgs);
    }

    @AfterAll
    static void stopStub() {
        BEDROCK.close();
    }

    @Test
    void healthyBedrockAnswersWithTwoClaudeCallsAndOneTitanCall() throws Exception {
        ask().andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.answer").value("Students must attend at least 75 percent of lectures. [1]"))
            .andExpect(jsonPath("$.references[0].number").value(1))
            .andExpect(jsonPath("$.references[0].document").value("Attendance_Policy.pdf"))
            .andExpect(jsonPath("$.references[0].page").value(1));

        assertThat(BEDROCK.titan().requests()).isEqualTo(1);    // the question's embedding
        assertThat(BEDROCK.claude().requests()).isEqualTo(2);   // decomposition + answer
    }

    @Test
    void throttlingOnceIsRetriedAndTheVisitorStillGetsTheAnswer() throws Exception {
        BEDROCK.claude().failNext(1, THROTTLED);

        ask().andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.references[0].document").value("Attendance_Policy.pdf"));

        assertThat(BEDROCK.claude().requests()).as("throttled + retry, then the answer call").isEqualTo(3);
    }

    @Test
    void throttlingThatPersistsFailsWithLlmUnavailableAfterExactlyOneRetry() throws Exception {
        BEDROCK.claude().failAlways(THROTTLED);

        assertLlmUnavailable(ask());

        assertThat(BEDROCK.claude().requests()).isEqualTo(2);
        // Audited as a failed question: no answer, decomposition never produced.
        List<QaLog> rows = qaLogs.findTop20ByOrganizationIdOrderByCreatedAtDesc(org.organization().id());
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.getOutcome()).isEqualTo(QaOutcome.FAILED);
            assertThat(row.getAnswer()).isNull();
            assertThat(row.getDecompositionJson()).isNull();
        });
    }

    @Test
    void serverErrorsAreRetriedOnceThenFailCleanly() throws Exception {
        BEDROCK.claude().failAlways(SERVER_ERROR);

        assertLlmUnavailable(ask());

        assertThat(BEDROCK.claude().requests()).isEqualTo(2);
    }

    @Test
    void accessDeniedIsNotRetriedAndNoAwsDetailReachesTheVisitor() throws Exception {
        BEDROCK.claude().failAlways(ACCESS_DENIED);

        String body = assertLlmUnavailable(ask());

        assertThat(BEDROCK.claude().requests()).as("a permanent error is not retried").isEqualTo(1);
        assertThat(body).doesNotContain("arn:", ACCOUNT_ID, "AccessDenied", "not authorized", "bedrock",
            "Bedrock", "test-claude", "stub-request-id", "Exception");
    }

    @Test
    void anAttemptSlowerThanTheAttemptTimeoutIsAbandonedAndRetried() throws Exception {
        BEDROCK.claude().failNext(1, SLOWER_THAN_THE_ATTEMPT_TIMEOUT);

        ask().andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"));

        assertThat(BEDROCK.claude().requests()).isEqualTo(3);
    }

    @Test
    void aModelThatNeverAnswersInTimeFailsWithinTheCallBudget() throws Exception {
        BEDROCK.claude().failAlways(SLOWER_THAN_THE_ATTEMPT_TIMEOUT);

        long started = System.nanoTime();
        assertLlmUnavailable(ask());
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;

        assertThat(BEDROCK.claude().requests()).isEqualTo(2);
        // Two 1 s attempts plus backoff: well under the 2.5 s the model would have taken twice.
        assertThat(elapsedMs).isLessThan(5_000);
    }

    @Test
    void titanFailingOnTheQuestionIsLlmUnavailableAndClaudeIsNeverCalled() throws Exception {
        BEDROCK.titan().failAlways(SERVER_ERROR);

        assertLlmUnavailable(ask());

        assertThat(BEDROCK.titan().requests()).isEqualTo(2);
        assertThat(BEDROCK.claude().requests()).isZero();
    }

    @Test
    void titanFailingDuringUploadMarksTheDocumentFailedWithAReason() throws Exception {
        BEDROCK.titan().failAlways(THROTTLED);

        String body = upload("Leave_Policy.pdf")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("FAILED"))
            .andExpect(jsonPath("$.errorMessage").value(Matchers.startsWith("The embedding service")))
            .andExpect(jsonPath("$.chunkCount").value(0))
            .andReturn().getResponse().getContentAsString();
        UUID documentId = UUID.fromString(json.readTree(body).path("id").asText());

        assertThat(BEDROCK.titan().requests()).isEqualTo(2);
        assertThat(body).doesNotContain("ThrottlingException", "Too many requests");
        assertThat(chunks.countByOrganizationIdAndDocumentId(org.organization().id(), documentId)).isZero();

        // The list shows it as FAILED (not stuck in PROCESSING); the first document is untouched.
        mvc.perform(get("/api/dashboard/documents").header(HttpHeaders.AUTHORIZATION, bearer()))
            .andExpect(jsonPath("$.documents[?(@.filename == 'Leave_Policy.pdf')].status").value("FAILED"))
            .andExpect(jsonPath("$.documents[?(@.filename == 'Attendance_Policy.pdf')].status").value("READY"));
    }

    // ---------------------------------------------------------------- helpers

    /** 503, the documented code and message, and nothing else in the body. Returns the body. */
    private String assertLlmUnavailable(ResultActions result) throws Exception {
        MvcResult response = result
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.error").value("LLM_UNAVAILABLE"))
            .andExpect(jsonPath("$.message").value(LLM_UNAVAILABLE_MESSAGE))
            .andReturn();
        String body = response.getResponse().getContentAsString();
        JsonNode node = json.readTree(body);
        assertThat(node.properties()).extracting(Map.Entry::getKey).containsExactly("error", "message");
        return body;
    }

    private AuthResponse register(String name) {
        AuthResponse response = authService.register(new RegisterRequest(
            name, "faults-" + UUID.randomUUID() + "@example.test", "a-long-test-password"));
        createdOrgs.add(response.organization().id());
        return response;
    }

    private ResultActions upload(String filename) throws Exception {
        byte[] pdf = TestPdfs.pdf(List.of(
            "Attendance Policy. Students must attend at least 75 percent of lectures in every course."));
        return mvc.perform(multipart("/api/dashboard/documents")
            .file(new MockMultipartFile("file", filename, "application/pdf", pdf))
            .header(HttpHeaders.AUTHORIZATION, bearer()));
    }

    private ResultActions ask() throws Exception {
        String body = json.writeValueAsString(Map.of(
            "assistantToken", assistantToken, "question", "What is the attendance policy?"));
        return mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String bearer() {
        return "Bearer " + org.accessToken();
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("bedrock-faults-test-storage");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
