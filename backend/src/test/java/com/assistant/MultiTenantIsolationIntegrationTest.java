package com.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.assistant.auth.AuthDtos.AuthResponse;
import com.assistant.auth.AuthDtos.RegisterRequest;
import com.assistant.auth.AuthService;
import com.assistant.knowledgebase.ChunkRepository;
import com.assistant.knowledgebase.DocumentStorage;
import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.pipeline.QaLog;
import com.assistant.pipeline.QaLogRepository;
import com.assistant.support.FakeAiConfig;
import com.assistant.support.FakeLlmClient;
import com.assistant.support.TestPdfs;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.OrganizationRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Phase 11: multi-tenant isolation, end to end through the HTTP API. Two organizations with
 * knowledge bases from different domains: Acme University (org A: attendance and scholarship
 * rules) and Globex Corporation (org B: HR leave and remote-work policies).
 *
 * <p>Each test checks one way org A could reach org B's data: through its assistant's
 * answers, with its assistant token on the dashboard API, with its JWT on org B's documents,
 * through any other dashboard read, or by editing its JWT. Every check that something is
 * blocked is paired with a control showing the same request works for the rightful owner, so
 * a pass can't come from a request that was broken anyway.
 *
 * <p>Runs on the real app (security filters, controllers, SQL, pgvector) with the offline AI
 * fakes. Summarized in docs/isolation-tests.md.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeAiConfig.class)
class MultiTenantIsolationIntegrationTest {

    private static final Path STORAGE_ROOT = createTempDir();

    /** A question only org B's documents can answer. */
    private static final String LEAVE_QUESTION = "How many days of paid annual leave does an employee receive?";
    private static final String LEAVE_TEXT = "Annual Leave. Every employee receives 25 days of paid annual leave "
        + "per calendar year. Up to 5 unused days may be carried over into the next year.";
    private static final String REMOTE_TEXT = "Remote Work. Employees may work remotely up to three days per week "
        + "with the approval of their line manager.";
    /** Strings that only occur in org B's documents or identity. None may ever reach org A. */
    private static final List<String> ORG_B_MARKERS = List.of("25 days", "carried over", "three days per week",
        "line manager", "Leave_Policy.pdf", "Remote_Work_Policy.pdf", "Globex");

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", STORAGE_ROOT::toString);
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private AuthService authService;
    @Autowired private AssistantService assistantService;
    @Autowired private OrganizationRepository organizations;
    @Autowired private ChunkRepository chunks;
    @Autowired private DocumentStorage storage;
    @Autowired private QaLogRepository qaLogs;
    @Autowired private FakeLlmClient fakeLlm;
    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping handlerMapping;

    private final List<UUID> createdOrgs = new ArrayList<>();
    private Org orgA;
    private Org orgB;

    /** One organization as the tests see it. */
    private record Org(UUID id, String name, String jwt, String assistantToken, Map<String, UUID> documents) {

        Set<UUID> documentIds() {
            return Set.copyOf(documents.values());
        }
    }

    @BeforeEach
    void twoOrganizationsWithDifferentKnowledgeDomains() throws Exception {
        fakeLlm.reset();
        orgA = register("Acme University", Map.of(
            "Attendance_Policy.pdf", "Attendance Policy. Students must attend at least 75 percent of lectures in "
                + "every course. Students below 75 percent attendance may not sit the final exam.",
            "Scholarship_Rules.pdf", "Merit Scholarship. Students in year 2 or above with a GPA of 7.5 or higher "
                + "on the 10-point scale are eligible for the Merit Scholarship."));
        orgB = register("Globex Corporation", Map.of(
            "Leave_Policy.pdf", LEAVE_TEXT,
            "Remote_Work_Policy.pdf", REMOTE_TEXT));
        fakeLlm.reset();
    }

    @AfterEach
    void cleanUp() {
        fakeLlm.reset();
        organizations.deleteAllById(createdOrgs);
    }

    // ---------------------------------------------------------------- 1. assistant answers

    @Test
    void orgAsAssistantCannotAnswerFromOrgBsDocuments() throws Exception {
        // Control: the question is answerable, by org B's own assistant.
        ask(orgB, LEAVE_QUESTION)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("25 days")))
            .andExpect(jsonPath("$.references[0].document").value("Leave_Policy.pdf"));
        fakeLlm.reset();

        // Org A's assistant: "not found in the knowledge base", none of org B's content.
        String body = ask(orgA, LEAVE_QUESTION)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("couldn't find the answer")))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("Acme University")))
            .andExpect(jsonPath("$.references").isEmpty())
            .andExpect(jsonPath("$.decisionsUsed").isEmpty())
            .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(ORG_B_MARKERS);

        // Even org B's sentence pasted word for word as the question finds nothing of org B's.
        String verbatim = ask(orgA, LEAVE_TEXT)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"))
            .andExpect(jsonPath("$.references").isEmpty())
            .andReturn().getResponse().getContentAsString();
        assertThat(verbatim).doesNotContain("Leave_Policy.pdf", "Remote_Work_Policy.pdf", "Globex", "carried over");

        // The model never saw a word of org B's documents, and org A's audit log holds none.
        assertNoOrgBExcerptReachedTheLlm();
        for (QaLog row : qaLogs.findTop20ByOrganizationIdOrderByCreatedAtDesc(orgA.id())) {
            assertThat(String.valueOf(row.getAnswer()) + row.getReferencesJson())
                .doesNotContain("25 days", "Leave_Policy.pdf", "Remote_Work_Policy.pdf", "Globex");
        }

        // And the other way round: org B's assistant knows nothing of org A's attendance rules.
        ask(orgB, "What is the minimum lecture attendance required to sit the final exam?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("NOT_IN_KNOWLEDGE_BASE"))
            .andExpect(jsonPath("$.answer").value(Matchers.not(Matchers.containsString("75 percent"))));
    }

    @Test
    void whenOrgAsAssistantDoesAnswerOnlyOrgAsExcerptsReachTheLlm() throws Exception {
        // Half of this question is org A's, half org B's: retrieval finds org A's half only.
        ask(orgA, "What is the attendance policy, and how many days of paid annual leave do employees get?")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("ANSWERED"))
            .andExpect(jsonPath("$.answer").value(Matchers.containsString("75 percent")))
            .andExpect(jsonPath("$.answer").value(Matchers.not(Matchers.containsString("25 days"))))
            .andExpect(jsonPath("$.references[*].document").value(Matchers.everyItem(
                Matchers.is(Matchers.in(orgA.documents().keySet())))));

        assertThat(fakeLlm.contextSeen()).as("excerpts sent to the LLM").isNotEmpty()
            .allSatisfy(chunk -> assertThat(orgA.documentIds()).contains(chunk.documentId()));
    }

    // ---------------------------------------------------------------- 2. assistant token vs dashboard

    @Test
    void orgAsAssistantTokenIsRejectedByEveryDashboardEndpoint() throws Exception {
        List<Endpoint> endpoints = dashboardEndpoints();
        assertThat(endpoints).extracting(Endpoint::toString).contains(
            "GET /api/dashboard/me", "GET /api/dashboard/documents", "POST /api/dashboard/documents",
            "GET /api/dashboard/documents/{id}", "DELETE /api/dashboard/documents/{id}",
            "POST /api/dashboard/documents/{id}/retry",
            "GET /api/dashboard/assistant", "POST /api/dashboard/assistant/regenerate",
            "POST /api/dashboard/retrieval/preview", "GET /api/dashboard/usage");

        UUID ownDocument = orgA.documents().get("Attendance_Policy.pdf");
        for (Endpoint endpoint : endpoints) {
            expectUnauthorized(endpoint.request(ownDocument)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + orgA.assistantToken()), endpoint);
        }
        // Nor as a query parameter, or as the raw header value.
        expectUnauthorized(get("/api/dashboard/documents").param("access_token", orgA.assistantToken()), null);
        expectUnauthorized(get("/api/dashboard/documents").header(HttpHeaders.AUTHORIZATION, orgA.assistantToken()), null);

        // Nothing happened: the token wasn't rotated, the document wasn't deleted, nothing was uploaded.
        assertThat(assistantService.getForOrganization(orgA.id()).token()).isEqualTo(orgA.assistantToken());
        dashboardGet(orgA, "/api/dashboard/documents")
            .andExpect(jsonPath("$.documents.length()").value(2))
            .andExpect(jsonPath("$.documents[*].id").value(Matchers.hasItem(ownDocument.toString())));

        // Control: with org A's JWT every one of those endpoints works (deletion last). Retrying a
        // READY document is refused by the handler itself, which shows the request got through.
        for (Endpoint endpoint : endpoints.stream().sorted(Comparator.comparing(e -> e.method() == HttpMethod.DELETE)).toList()) {
            MockHttpServletResponse response = mvc.perform(endpoint.request(ownDocument)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + orgA.jwt()))
                .andReturn().getResponse();
            if (endpoint.pattern().endsWith("/retry")) {
                assertThat(response.getStatus()).as(endpoint + " with the organization's JWT").isEqualTo(409);
                assertThat(json.readTree(response.getContentAsString()).path("error").asText())
                    .isEqualTo("DOCUMENT_NOT_FAILED");
            } else {
                assertThat(response.getStatus()).as(endpoint + " with the organization's JWT").isBetween(200, 299);
            }
        }

        // The converse: a dashboard JWT is not an assistant token either.
        ask(orgA.jwt(), "What is the attendance policy?")
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.error").value("INVALID_ASSISTANT_TOKEN"));
    }

    // ---------------------------------------------------------------- 3. JWT vs another org's documents

    @Test
    void orgAsJwtCannotFetchOrDeleteOrgBsDocumentsAndLearnsNothingAboutThem() throws Exception {
        UUID orgBDocument = orgB.documents().get("Leave_Policy.pdf");
        UUID neverExisted = UUID.randomUUID();
        long orgBChunks = chunks.countByOrganizationIdAndDocumentId(orgB.id(), orgBDocument);
        assertThat(orgBChunks).isPositive();

        // Org A's list holds only org A's documents.
        dashboardGet(orgA, "/api/dashboard/documents")
            .andExpect(jsonPath("$.documents.length()").value(2))
            .andExpect(jsonPath("$.documents[*].filename").value(Matchers.containsInAnyOrder(
                "Attendance_Policy.pdf", "Scholarship_Rules.pdf")));

        // Fetch and delete: 404, byte-for-byte the same as for an ID that never existed.
        String fetchOther = dashboardGet(orgA, "/api/dashboard/documents/" + orgBDocument)
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("DOCUMENT_NOT_FOUND"))
            .andReturn().getResponse().getContentAsString();
        String fetchMissing = dashboardGet(orgA, "/api/dashboard/documents/" + neverExisted)
            .andExpect(status().isNotFound())
            .andReturn().getResponse().getContentAsString();
        assertThat(fetchOther).isEqualTo(fetchMissing);

        String deleteOther = mvc.perform(delete("/api/dashboard/documents/" + orgBDocument)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + orgA.jwt()))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("DOCUMENT_NOT_FOUND"))
            .andReturn().getResponse().getContentAsString();
        String deleteMissing = mvc.perform(delete("/api/dashboard/documents/" + neverExisted)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + orgA.jwt()))
            .andExpect(status().isNotFound())
            .andReturn().getResponse().getContentAsString();
        assertThat(deleteOther).isEqualTo(deleteMissing);

        String retryOther = mvc.perform(post("/api/dashboard/documents/" + orgBDocument + "/retry")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + orgA.jwt()))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("DOCUMENT_NOT_FOUND"))
            .andReturn().getResponse().getContentAsString();
        String retryMissing = mvc.perform(post("/api/dashboard/documents/" + neverExisted + "/retry")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + orgA.jwt()))
            .andExpect(status().isNotFound())
            .andReturn().getResponse().getContentAsString();
        assertThat(retryOther).isEqualTo(retryMissing);

        // Org B's document is untouched: row, chunks and stored file.
        dashboardGet(orgB, "/api/dashboard/documents/" + orgBDocument)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.filename").value("Leave_Policy.pdf"))
            .andExpect(jsonPath("$.status").value("READY"))
            .andExpect(jsonPath("$.chunkCount").value(orgBChunks));
        assertThat(chunks.countByOrganizationIdAndDocumentId(orgB.id(), orgBDocument)).isEqualTo(orgBChunks);
        assertThat(storage.exists(orgB.id(), orgBDocument)).isTrue();

        // Control: org A can fetch and delete its own documents the same way.
        UUID ownDocument = orgA.documents().get("Scholarship_Rules.pdf");
        dashboardGet(orgA, "/api/dashboard/documents/" + ownDocument)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.filename").value("Scholarship_Rules.pdf"));
        mvc.perform(delete("/api/dashboard/documents/" + ownDocument)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + orgA.jwt()))
            .andExpect(status().isNoContent());
    }

    // ---------------------------------------------------------------- 4. every other dashboard read

    @Test
    void everyOtherDashboardReadIsScopedToTheCallersOrganization() throws Exception {
        ask(orgA, "What is the attendance policy?").andExpect(status().isOk());
        ask(orgB, LEAVE_QUESTION).andExpect(status().isOk());
        ask(orgB, "Can I work remotely?").andExpect(status().isOk());

        dashboardGet(orgA, "/api/dashboard/me")
            .andExpect(jsonPath("$.id").value(orgA.id().toString()))
            .andExpect(jsonPath("$.name").value("Acme University"));
        dashboardGet(orgA, "/api/dashboard/assistant")
            .andExpect(jsonPath("$.token").value(orgA.assistantToken()));
        dashboardGet(orgA, "/api/dashboard/usage")
            .andExpect(jsonPath("$.totals.questionsAsked").value(1))
            .andExpect(jsonPath("$.recentQuestions.length()").value(1))
            .andExpect(jsonPath("$.recentQuestions[0].question").value("What is the attendance policy?"));

        // Retrieval preview of org B's own sentence: only org A's chunks are scored.
        mvc.perform(post("/api/dashboard/retrieval/preview")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + orgA.jwt())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("question", LEAVE_TEXT))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.results[*].document").value(Matchers.everyItem(
                Matchers.is(Matchers.in(orgA.documents().keySet())))))
            .andExpect(jsonPath("$.results[*].excerpt").value(Matchers.everyItem(
                Matchers.not(Matchers.containsString("25 days")))));

        // Rotating org A's assistant token leaves org B's alone.
        mvc.perform(post("/api/dashboard/assistant/regenerate").header(HttpHeaders.AUTHORIZATION, "Bearer " + orgA.jwt()))
            .andExpect(status().isOk());
        assertThat(assistantService.getForOrganization(orgB.id()).token()).isEqualTo(orgB.assistantToken());
        ask(orgB, LEAVE_QUESTION).andExpect(jsonPath("$.outcome").value("ANSWERED"));
    }

    // ---------------------------------------------------------------- 5. forged identity

    @Test
    void editingOrUnsigningTheJwtCannotSwitchToAnotherOrganization() throws Exception {
        String[] parts = orgA.jwt().split("\\.");
        String header = decode(parts[0]);
        String payload = decode(parts[1]);
        assertThat(payload).contains(orgA.id().toString());
        String payloadForB = payload.replace(orgA.id().toString(), orgB.id().toString());

        // Org A's real token with the organization ID changed to org B's: the signature no longer matches.
        String edited = parts[0] + "." + encode(payloadForB) + "." + parts[2];
        // The same claims with the signature removed ("alg": "none").
        String unsigned = encode(header.replaceAll("\"alg\"\\s*:\\s*\"[A-Z0-9]+\"", "\"alg\":\"none\"")) + "."
            + encode(payloadForB) + ".";

        for (String forged : List.of(edited, unsigned)) {
            for (String path : List.of("/api/dashboard/documents", "/api/dashboard/me", "/api/dashboard/usage")) {
                mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + forged))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
            }
        }
        // Control: the untouched token still works, for org A.
        dashboardGet(orgA, "/api/dashboard/me").andExpect(jsonPath("$.id").value(orgA.id().toString()));
    }

    // ---------------------------------------------------------------- helpers

    private record Endpoint(HttpMethod method, String pattern) {

        MockHttpServletRequestBuilder request(UUID documentId) {
            String uri = pattern.replace("{id}", documentId.toString());
            if (method == HttpMethod.POST && pattern.equals("/api/dashboard/documents")) {
                return multipart(uri).file(new MockMultipartFile("file", "Probe.pdf", "application/pdf",
                    TestPdfs.pdf(List.of("A probe document."))));
            }
            MockHttpServletRequestBuilder builder = MockMvcRequestBuilders.request(method, uri);
            return method == HttpMethod.POST
                ? builder.contentType(MediaType.APPLICATION_JSON).content("{\"question\": \"attendance\"}")
                : builder;
        }

        @Override
        public String toString() {
            return method + " " + pattern;
        }
    }

    /** Every handler the application maps under /api/dashboard, found at runtime. */
    private List<Endpoint> dashboardEndpoints() {
        List<Endpoint> endpoints = new ArrayList<>();
        for (RequestMappingInfo info : handlerMapping.getHandlerMethods().keySet()) {
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith("/api/dashboard")) {
                    continue;
                }
                info.getMethodsCondition().getMethods().forEach(m -> endpoints.add(
                    new Endpoint(HttpMethod.valueOf(m.name()), pattern)));
            }
        }
        endpoints.sort(Comparator.comparing(Endpoint::toString));
        return endpoints;
    }

    private void expectUnauthorized(MockHttpServletRequestBuilder builder, Endpoint endpoint) throws Exception {
        MockHttpServletResponse response = mvc.perform(builder).andReturn().getResponse();
        assertThat(response.getStatus()).as(String.valueOf(endpoint)).isEqualTo(401);
        assertThat(json.readTree(response.getContentAsString()).path("error").asText())
            .as(String.valueOf(endpoint)).isEqualTo("UNAUTHORIZED");
    }

    private void assertNoOrgBExcerptReachedTheLlm() {
        Set<UUID> orgBDocuments = orgB.documentIds();
        assertThat(fakeLlm.contextSeen()).extracting(RetrievedChunk::documentId)
            .as("excerpts sent to the LLM").doesNotContainAnyElementsOf(orgBDocuments);
        assertThat(fakeLlm.contextSeen()).extracting(RetrievedChunk::text)
            .noneMatch(text -> text.contains("25 days") || text.contains("three days per week"));
    }

    private Org register(String name, Map<String, String> documents) throws Exception {
        AuthResponse auth = authService.register(new RegisterRequest(
            name, "isolation-" + UUID.randomUUID() + "@example.test", "a-long-test-password"));
        UUID id = auth.organization().id();
        createdOrgs.add(id);
        Map<String, UUID> uploaded = new LinkedHashMap<>();
        for (Map.Entry<String, String> document : documents.entrySet()) {
            String body = mvc.perform(multipart("/api/dashboard/documents")
                    .file(new MockMultipartFile("file", document.getKey(), "application/pdf",
                        TestPdfs.pdf(List.of(document.getValue()))))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + auth.accessToken()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("READY"))
                .andReturn().getResponse().getContentAsString();
            uploaded.put(document.getKey(), UUID.fromString(json.readTree(body).path("id").asText()));
        }
        return new Org(id, name, auth.accessToken(), assistantService.getForOrganization(id).token(),
            Map.copyOf(uploaded));
    }

    private ResultActions ask(Org org, String question) throws Exception {
        return ask(org.assistantToken(), question);
    }

    private ResultActions ask(String assistantToken, String question) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assistantToken", assistantToken);
        body.put("question", question);
        return mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private ResultActions dashboardGet(Org org, String path) throws Exception {
        return mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + org.jwt()));
    }

    private static String decode(String base64Url) {
        return new String(Base64.getUrlDecoder().decode(base64Url), StandardCharsets.UTF_8);
    }

    private static String encode(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("isolation-test-storage");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
