package com.assistant.knowledgebase;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.auth.AuthDtos.RegisterRequest;
import com.assistant.knowledgebase.KnowledgeBaseDtos.DocumentView;
import com.assistant.auth.AuthService;
import com.assistant.support.FakeLlmClient;
import com.assistant.tenant.OrganizationRepository;
import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Retrieval quality with the real local embedding model ({@code EMBEDDING_PROVIDER=local}) on the
 * committed test data: the four organizations' PDFs (org-a, org-b, org-c, org-d) and their
 * questions. Only the LLM is faked; embeddings and the hybrid search are real.
 *
 * <p>Checks that every answerable question's best chunk comes from the right document and
 * scores above the model's default "not in the knowledge base" threshold (0.35), which uncovered
 * questions stay below, apart from the few listed in {@link #LEFT_TO_THE_LLM}. Also checks that
 * a follow-up question finds its document through the earlier question.
 */
@SpringBootTest(properties = "app.embedding.provider=local")
@ActiveProfiles("test")
@Import(LocalEmbeddingRetrievalIntegrationTest.FakeLlmOnly.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LocalEmbeddingRetrievalIntegrationTest {

    private static final Path TEST_DATA = locateTestData();
    private static final Path STORAGE_ROOT = createTempDir();

    /** Ash Hospitality (org-c) has no entries in test-questions.json; its questions are here. */
    private static final List<Question> HOTEL_QUESTIONS = List.of(
        new Question("C1", "org-c", "What is the cancellation fee if I cancel 30 hours before check-in?",
            List.of("Booking_and_Cancellation_Policy.pdf")),
        new Question("C2", "org-c", "How long does a refund take?", List.of("Booking_and_Cancellation_Policy.pdf")),
        new Question("C3", "org-c", "What is the penalty for smoking in my room?",
            List.of("Guest_Conduct_and_House_Rules.pdf")),
        new Question("C4", "org-c", "What happens if I tamper with the smoke detector?",
            List.of("Guest_Conduct_and_House_Rules.pdf")),
        new Question("C5", "org-c", "What time is breakfast on Sunday?", List.of("Hotel_Services_and_Amenities.pdf")),
        new Question("C6", "org-c", "Can I check out late?", List.of("Hotel_Services_and_Amenities.pdf")),
        new Question("C7", "org-c", "Do you allow pets?", List.of("Guest_Conduct_and_House_Rules.pdf")),
        new Question("C8", "org-c", "Do you have a casino?", List.of()),
        new Question("C9", "org-c", "Who won the football world cup?", List.of()),
        new Question("C10", "org-c", "What does Ash Hospitality do?", List.of("About_Ash_Hospitality.pdf")),
        new Question("C11", "org-c", "How can I book an appointment?",
            List.of("About_Ash_Hospitality.pdf", "Hotel_Services_and_Amenities.pdf")));

    /**
     * Not covered, but scoring above 0.35, so they reach the LLM, whose "not in the knowledge base"
     * reply covers them (see test-data/test-questions.md). A11: Acme's leave-of-absence page is
     * close to a question about employees' annual leave (0.59). B7 (0.38) and C8, a casino (0.39),
     * are near misses: the price of a threshold low enough for vaguely worded questions. D13 (0.37),
     * asked about a scholarship Vicky's Restro doesn't offer, and D14 (0.41), valet parking, which
     * reads close to the reservation and seating pages, are near misses too.
     */
    private static final List<String> LEFT_TO_THE_LLM = List.of("A11", "B7", "C8", "D13", "D14");

    record Question(String id, String folder, String text, List<String> documents) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FakeLlmOnly {

        @Bean
        @Primary
        FakeLlmClient fakeLlmClient() {
            return new FakeLlmClient();
        }
    }

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", STORAGE_ROOT::toString);
    }

    @Autowired private AuthService auth;
    @Autowired private DocumentIngestionService ingestion;
    @Autowired private RetrievalService retrieval;
    @Autowired private OrganizationRepository organizations;
    @Autowired private EmbeddingClient embeddingClient;
    @Autowired private ObjectMapper json;

    private final Map<String, UUID> orgs = new LinkedHashMap<>();
    private final List<Question> questions = new ArrayList<>();

    @BeforeAll
    void loadAllThreeOrganizations() throws IOException {
        assertThat(embeddingClient).isInstanceOf(LocalEmbeddingClient.class);
        for (String folder : List.of("org-a", "org-b", "org-c", "org-d")) {
            UUID id = auth.register(new RegisterRequest("Local embeddings " + folder,
                "local-embeddings-" + UUID.randomUUID() + "@example.test", "a-long-test-password")).organization().id();
            orgs.put(folder, id);
            try (Stream<Path> files = Files.list(TEST_DATA.resolve(folder))) {
                for (Path pdf : files.filter(f -> f.toString().endsWith(".pdf")).sorted().toList()) {
                    DocumentView view = ingestion.upload(id, new MockMultipartFile("file",
                        pdf.getFileName().toString(), "application/pdf", Files.readAllBytes(pdf)));
                    assertThat(view.status().name()).as(pdf.getFileName().toString()).isEqualTo("READY");
                }
            }
        }
        JsonNode set = json.readTree(TEST_DATA.resolve("test-questions.json").toFile());
        for (JsonNode q : set.path("questions")) {
            String folder = set.path("organizations").path(q.path("org").asText()).path("folder").asText();
            List<String> documents = new ArrayList<>();
            q.path("expect").path("documents").forEach(d -> documents.add(d.asText()));
            if (!"ANSWERED".equals(q.path("expect").path("outcome").asText())
                && !"DECISION".equals(q.path("expect").path("outcome").asText())) {
                documents.clear();
            }
            questions.add(new Question(q.path("id").asText(), folder, q.path("question").asText(), documents));
        }
        questions.addAll(HOTEL_QUESTIONS);
    }

    @AfterAll
    void cleanUp() {
        organizations.deleteAllById(orgs.values());
    }

    @Test
    void everyAnswerableQuestionRetrievesItsDocumentAboveTheThreshold() {
        for (Question q : questions) {
            if (q.documents().isEmpty()) {
                continue;
            }
            RetrievalResult result = retrieval.search(orgs.get(q.folder()), q.text());
            assertThat(result.minScore()).isEqualTo(0.35);
            assertThat(result.relevant()).as(q.id() + " relevant (top score " + result.topScore() + ")").isTrue();
            assertThat(result.candidates().get(0).documentName()).as(q.id() + " best chunk")
                .isIn(q.documents());
        }
    }

    @Test
    void questionsTheDocumentsDontCoverFallBelowTheThreshold() {
        for (Question q : questions) {
            if (!q.documents().isEmpty() || LEFT_TO_THE_LLM.contains(q.id())) {
                continue;
            }
            RetrievalResult result = retrieval.search(orgs.get(q.folder()), q.text());
            assertThat(result.relevant()).as(q.id() + " not relevant (top score " + result.topScore() + ")").isFalse();
        }
    }

    @Test
    void aFollowUpFindsItsDocumentThroughTheEarlierQuestion() {
        UUID hotel = orgs.get("org-c");

        assertThat(retrieval.search(hotel, "What do they do?").relevant()).isFalse();
        RetrievalResult followUp = retrieval.search(hotel, "What do they do?", List.of("What is Ash Hospitality?"));
        assertThat(followUp.relevant()).isTrue();
        assertThat(followUp.candidates().get(0).documentName()).isEqualTo("About_Ash_Hospitality.pdf");

        RetrievalResult parking = retrieval.search(hotel, "Is it free?", List.of("Can I park my car at the hotel?"));
        assertThat(parking.candidates().get(0).citation()).isEqualTo("Hotel_Services_and_Amenities.pdf — Page 2");
    }

    private static Path locateTestData() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isRegularFile(dir.resolve("test-data/test-questions.json"))) {
                return dir.resolve("test-data");
            }
        }
        throw new IllegalStateException("test-data/ not found above " + Path.of("").toAbsolutePath());
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("local-embeddings-test");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
