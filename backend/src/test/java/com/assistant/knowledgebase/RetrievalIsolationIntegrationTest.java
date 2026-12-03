package com.assistant.knowledgebase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.assistant.auth.AuthDtos.AuthResponse;
import com.assistant.auth.AuthDtos.RegisterRequest;
import com.assistant.auth.AuthService;
import com.assistant.support.FakeEmbeddingClient;
import com.assistant.support.FakeEmbeddingConfig;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.ResolvedAssistant;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Phase 5 acceptance: hybrid retrieval only ever reads the asking organization's chunks,
 * flags off-topic questions as not relevant, and returns the top-k best first.
 * Offline FakeEmbeddingClient; every test is rolled back.
 */
@SpringBootTest(properties = {"app.retrieval.top-k=5", "app.retrieval.min-score=0.20"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeEmbeddingConfig.class)
@Transactional
class RetrievalIsolationIntegrationTest {

    private static final String SCHOLARSHIP_QUESTION = "Am I eligible for the merit scholarship with a GPA of 3.6?";

    @Autowired private RetrievalService retrieval;
    @Autowired private AuthService authService;
    @Autowired private AssistantService assistantService;
    @Autowired private DocumentRepository documents;
    @Autowired private ChunkRepository chunks;
    @Autowired private FakeEmbeddingClient embeddings;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;

    @Test
    void searchScopedToOneOrganizationNeverReturnsAnotherOrganizationsChunks() throws Exception {
        AuthResponse acme = register("Acme University");
        AuthResponse globex = register("Globex HR");
        seed(acme, "Scholarship_Policy.pdf",
            "Merit scholarship: students with a GPA of 3.5 or higher are eligible for the merit scholarship.",
            "Attendance: students must attend at least 75 percent of lectures in every course.");
        // Org B's chunk is an even closer match for the question, so it would win if the
        // organization filter were missing.
        seed(globex, "Globex_Benefits.pdf",
            "Merit scholarship GPA eligible: the Globex merit scholarship needs a GPA of 3.6 to be eligible.");

        // The pipeline's path: assistant token -> organization -> search.
        ResolvedAssistant acmeAssistant = assistantService.resolveOrThrow(assistantToken(acme));
        RetrievalResult forAcme = retrieval.search(acmeAssistant.organizationId(), SCHOLARSHIP_QUESTION);

        assertThat(forAcme.relevant()).isTrue();
        assertThat(forAcme.candidates()).extracting(RetrievedChunk::documentName)
            .containsOnly("Scholarship_Policy.pdf");
        assertThat(forAcme.candidates().get(0).text()).startsWith("Merit scholarship");
        assertThat(forAcme.candidates().get(0).citation()).isEqualTo("Scholarship_Policy.pdf — Page 1");

        RetrievalResult forGlobex = retrieval.search(globex.organization().id(), SCHOLARSHIP_QUESTION);
        assertThat(forGlobex.candidates()).extracting(RetrievedChunk::documentName)
            .containsOnly("Globex_Benefits.pdf");

        // Same through the dashboard preview: the JWT decides the organization.
        mvc.perform(post("/api/dashboard/retrieval/preview")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + globex.accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("question", SCHOLARSHIP_QUESTION))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.results.length()").value(1))
            .andExpect(jsonPath("$.results[0].document").value("Globex_Benefits.pdf"));
    }

    @Test
    void questionsTheKnowledgeBaseDoesNotCoverAreFlaggedNotRelevant() {
        AuthResponse acme = register("Acme University");
        AuthResponse globex = register("Globex HR");
        seed(acme, "Scholarship_Policy.pdf",
            "Merit scholarship: students with a GPA of 3.5 or higher are eligible for the merit scholarship.");
        seed(globex, "Leave_Policy.pdf",
            "Annual leave: every employee receives 25 days of paid annual leave per calendar year.");

        // Off-topic, and a question only org B's documents could answer.
        for (String question : List.of("Where can I buy a parking permit?",
                                       "How many days of annual leave does an employee receive?")) {
            RetrievalResult result = retrieval.search(acme.organization().id(), question);
            assertThat(result.relevant()).as(question).isFalse();
            assertThat(result.topScore()).as(question).isLessThan(0.20);
            assertThat(result.relevantChunks()).as(question).isEmpty();
        }
    }

    @Test
    void returnsTopKBestFirstAndKeywordScoreOnlyForMatchingChunks() {
        AuthResponse acme = register("Acme University");
        seed(acme, "Handbook.pdf",
            "Library hours: the library opens at 8am and closes at midnight on weekdays.",
            "Library fines: overdue library books cost 50 cents per day.",
            "Library cards are issued at the library front desk.",
            "Exams are held in the main hall during the last two weeks of term.",
            "Graduation ceremonies take place every June in the main hall.",
            "Parking permits are sold at the campus security office.",
            "The cafeteria serves lunch from noon until 2pm.");

        RetrievalResult result = retrieval.search(acme.organization().id(), "When does the library close on weekdays?");

        assertThat(result.candidates()).hasSize(5);
        assertThat(result.candidates()).extracting(RetrievedChunk::score)
            .isSortedAccordingTo((x, y) -> Double.compare(y, x));
        assertThat(result.candidates().get(0).text()).startsWith("Library hours");
        for (RetrievedChunk chunk : result.candidates()) {
            boolean mentionsLibrary = chunk.text().toLowerCase().contains("library");
            assertThat(chunk.keywordScore() > 0).as(chunk.text()).isEqualTo(mentionsLibrary);
        }
    }

    // ---------------------------------------------------------------- helpers

    private AuthResponse register(String name) {
        return authService.register(new RegisterRequest(
            name, "retrieval-" + UUID.randomUUID() + "@example.test", "a-long-test-password"));
    }

    private String assistantToken(AuthResponse org) {
        return assistantService.getForOrganization(org.organization().id()).token();
    }

    /** A READY document whose page N holds the N-th text, embedded like ingestion does. */
    private void seed(AuthResponse org, String filename, String... pages) {
        UUID orgId = org.organization().id();
        Document document = new Document(orgId, filename, pages.length, 1000);
        document.markReady();
        documents.saveAndFlush(document);
        for (int i = 0; i < pages.length; i++) {
            chunks.save(new Chunk(document.getId(), orgId, i, i + 1, pages[i], pages[i].length() / 4,
                embeddings.embed(pages[i]).vector()));
        }
        chunks.flush();
    }
}
