package com.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.assistant.auth.AuthDtos.AuthResponse;
import com.assistant.auth.AuthDtos.RegisterRequest;
import com.assistant.auth.AuthService;
import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.support.FakeAiConfig;
import com.assistant.support.FakeLlmClient;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.OrganizationRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
import org.springframework.test.web.servlet.MockMvc;

/**
 * The committed test data, end to end. Uploads the real PDFs from test-data/org-a,
 * test-data/org-b and test-data/org-d into three fresh organizations and asks every question in
 * test-data/test-questions.json.
 *
 * <p>Runs with the offline AI fakes, so it only checks what is deterministic without a model:
 * page numbers surviving extraction and chunking, tenant isolation for every question, the
 * System 1 decision values (facts come from the fake, values from the real rules), and the
 * questions neither knowledge base can answer. The model's wording is checked by hand with
 * {@code node scripts/demo-data.mjs ask} against the real app; see test-data/test-questions.md.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeAiConfig.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TestDataIntegrationTest {

    private static final Path TEST_DATA = locateTestData();
    private static final Path STORAGE_ROOT = createTempDir();

    /** Page counts of the committed PDFs, as described in test-data/org-a, org-b and org-d. */
    private static final Map<String, Integer> PAGE_COUNTS = Map.ofEntries(
        Map.entry("Academic_Calendar.pdf", 2), Map.entry("Attendance_Policy.pdf", 3),
        Map.entry("Scholarship_Rules.pdf", 5), Map.entry("Expense_Policy.pdf", 3),
        Map.entry("Leave_Policy.pdf", 3), Map.entry("Remote_Work_Policy.pdf", 2),
        Map.entry("Menu_and_Pricing.pdf", 10), Map.entry("Reservation_and_Seating_Policy.pdf", 10),
        Map.entry("Delivery_and_Takeaway_Policy.pdf", 10), Map.entry("Allergen_and_Dietary_Information.pdf", 10),
        Map.entry("Staff_Handbook.pdf", 10), Map.entry("Health_and_Hygiene_Standards.pdf", 10),
        Map.entry("Refund_and_Complaint_Policy.pdf", 10), Map.entry("Loyalty_Program_and_Promotions.pdf", 10),
        Map.entry("Supplier_and_Procurement_Policy.pdf", 10), Map.entry("Opening_Hours_and_Holiday_Schedule.pdf", 10));

    /** A phrase that occurs on exactly one page of a document. One per page of every PDF. */
    private record PageFact(String document, int page, String phrase) {
    }

    private static final List<PageFact> PAGE_FACTS = List.of(
        new PageFact("Scholarship_Rules.pdf", 1, "official conversion from the Scholarships Office"),
        new PageFact("Scholarship_Rules.pdf", 2, "cumulative GPA is 7.5 or higher"),
        new PageFact("Scholarship_Rules.pdf", 3, "selected for a university varsity team"),
        new PageFact("Scholarship_Rules.pdf", 4, "An extracurricular activity is a registered student society"),
        new PageFact("Scholarship_Rules.pdf", 5, "close on 15 October 2026 at 23:59"),
        new PageFact("Attendance_Policy.pdf", 1, "at least 75% of the scheduled classes"),
        new PageFact("Attendance_Policy.pdf", 2, "at most twice during a degree"),
        new PageFact("Attendance_Policy.pdf", 3, "Leave of Absence Request"),
        new PageFact("Academic_Calendar.pdf", 1, "Scholarship application deadline"),
        new PageFact("Academic_Calendar.pdf", 2, "Resit exam period"),
        new PageFact("Leave_Policy.pdf", 1, "25 days of paid annual leave"),
        new PageFact("Leave_Policy.pdf", 2, "Parental leave"),
        new PageFact("Leave_Policy.pdf", 3, "8 weeks before"),
        new PageFact("Remote_Work_Policy.pdf", 1, "Wednesday is an all-team office day"),
        new PageFact("Remote_Work_Policy.pdf", 2, "home office allowance of €300"),
        new PageFact("Expense_Policy.pdf", 1, "within 30 days"),
        new PageFact("Expense_Policy.pdf", 2, "€50 per day"),
        new PageFact("Expense_Policy.pdf", 3, "€1,000.01 to €5,000"),
        new PageFact("Menu_and_Pricing.pdf", 4, "Rs. 420"),
        new PageFact("Reservation_and_Seating_Policy.pdf", 4, "deposit of"),
        new PageFact("Delivery_and_Takeaway_Policy.pdf", 2, "minimum order for delivery"),
        new PageFact("Allergen_and_Dietary_Information.pdf", 2, "common food-safety practice"),
        new PageFact("Staff_Handbook.pdf", 6, "within 24 hours"),
        new PageFact("Health_and_Hygiene_Standards.pdf", 2, "5°C or below"),
        new PageFact("Refund_and_Complaint_Policy.pdf", 4, "Shift Manager"),
        new PageFact("Loyalty_Program_and_Promotions.pdf", 2, "1 point for every"),
        new PageFact("Supplier_and_Procurement_Policy.pdf", 8, "within 2 hours"),
        new PageFact("Opening_Hours_and_Holiday_Schedule.pdf", 1, "11:00 am to 11:00 pm"));

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", STORAGE_ROOT::toString);
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private AuthService authService;
    @Autowired private AssistantService assistantService;
    @Autowired private OrganizationRepository organizations;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private FakeLlmClient fakeLlm;

    // Shapes of test-data/test-questions.json.
    record QuestionSet(String description, Map<String, OrgSpec> organizations, List<Question> questions) {
    }

    record OrgSpec(String name, String email, String password, String folder) {
    }

    record Question(String id, String org, String category, String question, Expect expect) {
    }

    record Expect(String outcome, List<String> documents, Map<String, Object> decisions, List<String> mentions) {
    }

    /** One organization as loaded for the test: its uploaded documents by filename. */
    private record Org(UUID id, String name, String assistantToken, Map<String, UUID> documents) {
    }

    private QuestionSet questionSet;
    private final Map<String, Org> orgs = new LinkedHashMap<>();

    @BeforeAll
    void loadBothOrganizations() throws Exception {
        questionSet = json.readValue(TEST_DATA.resolve("test-questions.json").toFile(), QuestionSet.class);
        assertThat(questionSet.questions()).hasSizeGreaterThanOrEqualTo(10);
        for (Map.Entry<String, OrgSpec> entry : questionSet.organizations().entrySet()) {
            orgs.put(entry.getKey(), load(entry.getValue()));
        }
    }

    @BeforeEach
    void resetFake() {
        fakeLlm.reset();
    }

    @AfterAll
    void cleanUp() {
        fakeLlm.reset();
        organizations.deleteAllById(orgs.values().stream().map(Org::id).toList());
    }

    @Test
    void everyPageOfEveryPdfIsChunkedUnderItsOwnPageNumber() {
        for (Org org : orgs.values()) {
            for (Map.Entry<String, UUID> document : org.documents().entrySet()) {
                List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT page_number, chunk_text FROM chunks WHERE document_id = ?", document.getValue());
                Set<Integer> pages = new HashSet<>();
                rows.forEach(row -> pages.add((Integer) row.get("page_number")));
                int pageCount = PAGE_COUNTS.get(document.getKey());
                assertThat(pages).as(document.getKey() + " pages with chunks")
                    .isEqualTo(Set.copyOf(Stream.iterate(1, p -> p + 1).limit(pageCount).toList()));
            }
        }
        for (PageFact fact : PAGE_FACTS) {
            UUID documentId = orgs.values().stream().map(org -> org.documents().get(fact.document()))
                .filter(id -> id != null).findFirst().orElseThrow();
            List<Integer> pagesWithPhrase = jdbc.queryForList(
                    "SELECT page_number, chunk_text FROM chunks WHERE document_id = ?", documentId).stream()
                .filter(row -> normalize((String) row.get("chunk_text")).contains(fact.phrase()))
                .map(row -> (Integer) row.get("page_number")).distinct().toList();
            assertThat(pagesWithPhrase).as(fact.document() + ": \"" + fact.phrase() + "\"")
                .containsExactly(fact.page());
        }
    }

    @Test
    void everyQuestionIsAnsweredOnlyFromTheAskingOrganizationsDocuments() throws Exception {
        for (Question q : questionSet.questions()) {
            fakeLlm.reset();
            Org org = orgs.get(q.org());
            JsonNode response = ask(org, q.question());
            String what = q.id() + " (" + org.name() + ")";

            for (JsonNode reference : response.path("references")) {
                String document = reference.path("document").asText();
                assertThat(org.documents()).as(what + " cites its own documents").containsKey(document);
                assertThat(reference.path("page").asInt()).as(what + " page of " + document)
                    .isBetween(1, PAGE_COUNTS.get(document));
            }
            assertThat(fakeLlm.contextSeen()).as(what + " excerpts sent to the LLM")
                .extracting(RetrievedChunk::documentId).allMatch(org.documents()::containsValue);
            for (Org other : orgs.values()) {
                if (other != org) {
                    other.documents().keySet().forEach(name ->
                        assertThat(response.path("answer").asText()).as(what).doesNotContain(name));
                }
            }
            if (response.path("outcome").asText().equals("NOT_IN_KNOWLEDGE_BASE")) {
                assertThat(response.path("references")).as(what).isEmpty();
                assertThat(response.path("decisionsUsed")).as(what).isEmpty();
            }
        }

        // The same words asked to both assistants: each answers from its own leave-of-absence page.
        assertThat(references(ask(orgs.get("acme"), question("A4").question())))
            .containsExactly("Attendance_Policy.pdf p3");
        assertThat(references(ask(orgs.get("globex"), question("B3").question())))
            .containsExactly("Leave_Policy.pdf p3");
    }

    @Test
    void decisionQuestionsGetExactlyTheExpectedRuleResults() throws Exception {
        // B6 also expects a decision, but the fake embedder scores it 0.195, just under the
        // 0.20 threshold, so it isn't found offline; see test-data/test-questions.md.
        List<Question> withDecisions = questionSet.questions().stream()
            .filter(q -> !q.expect().decisions().isEmpty() && !q.id().equals("B6")).toList();
        assertThat(withDecisions).extracting(Question::id)
            .containsExactlyInAnyOrder("D3", "D5", "D6", "D10", "D12", "A3", "A5", "A6", "A7", "A8", "A9", "B2");

        for (Question q : withDecisions) {
            JsonNode response = ask(orgs.get(q.org()), q.question());
            assertThat(response.path("outcome").asText()).as(q.id()).isEqualTo(q.expect().outcome());
            assertThat(references(response)).as(q.id() + " references")
                .anyMatch(ref -> q.expect().documents().stream().anyMatch(ref::startsWith));

            Map<String, JsonNode> actual = new LinkedHashMap<>();
            for (JsonNode decision : response.path("decisionsUsed")) {
                JsonNode value = decision.path("status").asText().equals("DECIDED")
                    ? decision.path("value") : decision.path("status");
                actual.put(decision.path("name").asText(), value);
            }
            Map<String, JsonNode> expected = new LinkedHashMap<>();
            q.expect().decisions().forEach((name, value) -> expected.put(name, json.valueToTree(value)));
            assertThat(actual).as(q.id() + " decisions").isEqualTo(expected);
        }
    }

    @Test
    void questionsNeitherKnowledgeBaseCoversAreNotFound() throws Exception {
        // A12: nobody's documents. B7: only Acme's documents cover it, and B7 is asked to Globex.
        // D13: only Acme's documents cover it, and D13 is asked to Vicky's Restro. D14: nobody's.
        for (String id : List.of("A12", "B7", "D13", "D14")) {
            Question q = question(id);
            JsonNode response = ask(orgs.get(q.org()), q.question());
            assertThat(response.path("outcome").asText()).as(id).isEqualTo("NOT_IN_KNOWLEDGE_BASE");
            assertThat(response.path("answer").asText()).as(id)
                .contains("couldn't find the answer").contains(orgs.get(q.org()).name());
        }
        assertThat(fakeLlm.understandCalls()).as("the LLM is never asked").isZero();
    }

    private Org load(OrgSpec spec) throws Exception {
        // Fresh email so the run never collides with the demo organizations in a dev database.
        AuthResponse auth = authService.register(new RegisterRequest(
            spec.name(), "testdata-" + UUID.randomUUID() + "@example.test", "a-long-test-password"));
        UUID id = auth.organization().id();
        Map<String, UUID> documents = new LinkedHashMap<>();
        List<Path> pdfs;
        try (Stream<Path> files = Files.list(TEST_DATA.resolve(spec.folder()))) {
            pdfs = files.filter(f -> f.toString().endsWith(".pdf")).sorted().toList();
        }
        for (Path pdf : pdfs) {
            String filename = pdf.getFileName().toString();
            String body = mvc.perform(multipart("/api/dashboard/documents")
                    .file(new MockMultipartFile("file", filename, "application/pdf", Files.readAllBytes(pdf)))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + auth.accessToken()))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
            JsonNode document = json.readTree(body);
            assertThat(document.path("status").asText()).as(filename).isEqualTo("READY");
            assertThat(document.path("pageCount").asInt()).as(filename).isEqualTo(PAGE_COUNTS.get(filename));
            documents.put(filename, UUID.fromString(document.path("id").asText()));
        }
        // Every PDF found on disk was uploaded and came back READY, none lost or duplicated.
        assertThat(documents).as(spec.folder()).hasSize(pdfs.size());
        return new Org(id, spec.name(), assistantService.getForOrganization(id).token(), Map.copyOf(documents));
    }

    private JsonNode ask(Org org, String question) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assistantToken", org.assistantToken());
        body.put("question", question);
        String response = mvc.perform(post("/api/ask").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return json.readTree(response);
    }

    private Question question(String id) {
        return questionSet.questions().stream().filter(q -> q.id().equals(id)).findFirst().orElseThrow();
    }

    private static List<String> references(JsonNode response) {
        List<String> references = new ArrayList<>();
        response.path("references").forEach(r -> references.add(r.path("document").asText() + " p" + r.path("page").asInt()));
        return references;
    }

    /** PDF text extraction breaks lines; compare phrases with single spaces. */
    private static String normalize(String text) {
        return text.replaceAll("\\s+", " ");
    }

    /** test-data/ is a sibling of backend/; tests usually run from backend/, but don't rely on it. */
    private static Path locateTestData() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("test-data");
            if (Files.isRegularFile(candidate.resolve("test-questions.json"))) {
                return candidate;
            }
        }
        throw new IllegalStateException("test-data/test-questions.json not found above " + Path.of("").toAbsolutePath());
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("test-data-storage");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
