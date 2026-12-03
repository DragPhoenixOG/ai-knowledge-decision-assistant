package com.assistant.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.assistant.auth.AuthDtos.AuthResponse;
import com.assistant.auth.AuthDtos.RegisterRequest;
import com.assistant.auth.AuthService;
import com.assistant.llm.LlmClient;
import com.assistant.llm.QuestionType;
import com.assistant.support.FakeAiConfig;
import com.assistant.support.FakeLlmClient;
import com.assistant.support.TestPdfs;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.OrganizationRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The question pipeline through {@code POST /api/ask}: real PDF upload, chunking and
 * tenant-scoped retrieval, with the offline fakes standing in for Titan and Claude.
 * Data is committed (the upload path commits) and removed after each test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeAiConfig.class)
class AskPipelineIntegrationTest {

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
    @Autowired private FakeLlmClient fakeLlm;

    private final List<UUID> createdOrgs = new ArrayList<>();
    private String acmeToken;

    @BeforeEach
    void twoOrganizationsWithTheirOwnDocuments() throws Exception {
        fakeLlm.reset();
        AuthResponse acme = register("Acme University");
        AuthResponse globex = register("Globex HR");
        acmeToken = assistantService.getForOrganization(acme.organization().id()).token();

        upload(acme, "Attendance_Policy.pdf", List.of(
            "Library Rules. The library opens at 8am and closes at midnight on weekdays.",
            "Attendance Policy. Students must attend at least 75 percent of lectures in every course. "
                + "Students below 75 percent attendance may not sit the final exam."));
        upload(globex, "Leave_Policy.pdf", List.of(
            "Annual Leave. Every employee receives 25 days of paid annual leave per calendar year."));
    }

    @AfterEach
    void cleanUp() {
        fakeLlm.reset();
        organizations.deleteAllById(createdOrgs);
    }

    @Test
    void directInfoQuestionGetsAGroundedAnswerCitingTheUploadedPageAndNoDecisions() throws Exception {
        ask(acmeToken, "What is the attendance policy?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("75 percent")))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("Attendance_Policy.pdf — Page 2")))
            .andExpect(jsonPath("$.references.length()").value(1))
            .andExpect(jsonPath("$.references[0].document").value("Attendance_Policy.pdf"))
            .andExpect(jsonPath("$.references[0].page").value(2))
            .andExpect(jsonPath("$.decisionsUsed").isEmpty());

        assertThat(fakeLlm.understandCalls()).isEqualTo(1);
        assertThat(fakeLlm.answerCalls()).isEqualTo(1);
        assertThat(fakeLlm.lastDecomposition().questionType()).isEqualTo(QuestionType.POLICY);
        assertThat(fakeLlm.lastDecomposition().decisions()).isEmpty();
    }

    @Test
    void questionOnlyAnotherOrganizationCanAnswerIsNotFoundAndNeverReachesTheLlm() throws Exception {
        ask(acmeToken, "How many days of annual leave does an employee receive?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("Acme University")))
            .andExpect(jsonPath("$.answer").value(Matchers.not(Matchers.containsString("25 days"))))
            .andExpect(jsonPath("$.references").isEmpty());

        assertThat(fakeLlm.understandCalls()).isZero();
        assertThat(fakeLlm.answerCalls()).isZero();
    }

    @Test
    void modelSayingNotFoundOrFailingGivesACleanResponse() throws Exception {
        fakeLlm.answerNextWith(LlmClient.NOT_IN_KNOWLEDGE_BASE);
        ask(acmeToken, "What is the attendance policy for online courses?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"))
            .andExpect(jsonPath("$.references").isEmpty());

        fakeLlm.setFailing(true);
        ask(acmeToken, "What is the attendance policy?")
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.error").value("LLM_UNAVAILABLE"))
            .andExpect(jsonPath("$.message").value("The assistant is temporarily unavailable. Please try again in a moment."));
    }

    // ---------------------------------------------------------------- helpers

    private AuthResponse register(String name) {
        AuthResponse response = authService.register(new RegisterRequest(
            name, "pipeline-" + UUID.randomUUID() + "@example.test", "a-long-test-password"));
        createdOrgs.add(response.organization().id());
        return response;
    }

    private void upload(AuthResponse org, String filename, List<String> pages) throws Exception {
        mvc.perform(multipart("/api/dashboard/documents")
                .file(new MockMultipartFile("file", filename, "application/pdf", TestPdfs.pdf(pages)))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + org.accessToken()))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("READY"));
    }

    private ResultActions ask(String token, String question) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assistantToken", token);
        body.put("question", question);
        return mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("ask-pipeline-test-storage");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
