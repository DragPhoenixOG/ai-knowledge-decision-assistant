package com.assistant.knowledgebase;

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
import com.assistant.support.FakeEmbeddingClient;
import com.assistant.support.FakeAiConfig;
import com.assistant.support.TestPdfs;
import com.assistant.tenant.OrganizationRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Phase 3 acceptance: upload → READY with chunks, every limit with its error code,
 * delete, cross-org delete, and failures ending in FAILED (never stuck in PROCESSING).
 * Uses the offline FakeEmbeddingClient; data is committed and removed after each test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FakeAiConfig.class)
class DocumentUploadIntegrationTest {

    private static final Path STORAGE_ROOT = createTempDir();

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("app.storage.root", STORAGE_ROOT::toString);
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private AuthService authService;
    @Autowired private OrganizationRepository organizations;
    @Autowired private DocumentRepository documents;
    @Autowired private ChunkRepository chunks;
    @Autowired private DocumentStorage storage;
    @Autowired private FakeEmbeddingClient fakeEmbeddings;
    @Autowired private StaleProcessingSweeper sweeper;
    @Autowired private JdbcTemplate jdbc;

    private final List<UUID> createdOrgs = new ArrayList<>();
    private UUID orgA;
    private String jwtA;
    private String jwtB;

    @BeforeEach
    void registerTwoOrganizations() {
        AuthResponse a = register("Acme University");
        AuthResponse b = register("Globex HR");
        orgA = a.organization().id();
        jwtA = a.accessToken();
        jwtB = b.accessToken();
    }

    @AfterEach
    void cleanUp() {
        fakeEmbeddings.setFailing(false);
        organizations.deleteAllById(createdOrgs); // cascades to documents and chunks
    }

    @Test
    void validPdfIsChunkedEmbeddedStoredAndListed() throws Exception {
        String body = upload(jwtA, "Scholarship_Rules.pdf", TestPdfs.pdfWithPages(3))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("READY"))
            .andExpect(jsonPath("$.filename").value("Scholarship_Rules.pdf"))
            .andExpect(jsonPath("$.pageCount").value(3))
            .andExpect(jsonPath("$.errorMessage").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        UUID docId = UUID.fromString(json.readTree(body).path("id").asText());

        List<Chunk> stored = chunks.findAllByOrganizationIdAndDocumentIdOrderByChunkIndex(orgA, docId);
        assertThat(stored).isNotEmpty();
        assertThat(stored).extracting(Chunk::getPageNumber).contains(1, 2, 3).allMatch(p -> p >= 1 && p <= 3);
        assertThat(stored).allSatisfy(c -> {
            assertThat(c.getOrganizationId()).isEqualTo(orgA);
            assertThat(c.getEmbedding()).hasSize(Chunk.EMBEDDING_DIMENSIONS);
        });
        assertThat(stored.get(0).getChunkText()).contains("Section 1 of the sample handbook");
        assertThat(storage.exists(orgA, docId)).isTrue();

        mvc.perform(get("/api/dashboard/documents").header(HttpHeaders.AUTHORIZATION, bearer(jwtA)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.documents.length()").value(1))
            .andExpect(jsonPath("$.documents[0].chunkCount").value(stored.size()))
            .andExpect(jsonPath("$.limits.documentCount").value(1))
            .andExpect(jsonPath("$.limits.maxDocuments").value(10));
    }

    @Test
    void invalidUploadsAreRejectedWithClearErrorsAndLeaveNothingBehind() throws Exception {
        upload(jwtA, "Too_Long.pdf", TestPdfs.pdfWithPages(21))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("PAGE_LIMIT_EXCEEDED"))
            .andExpect(jsonPath("$.message").value("PDF has 21 pages; maximum is 20."));

        byte[] oversized = new byte[10 * 1024 * 1024 + 1];
        System.arraycopy("%PDF-1.7".getBytes(StandardCharsets.US_ASCII), 0, oversized, 0, 8);
        upload(jwtA, "Huge.pdf", oversized)
            .andExpect(status().isPayloadTooLarge())
            .andExpect(jsonPath("$.error").value("FILE_TOO_LARGE"));

        upload(jwtA, "notes.pdf", "just some text, not a PDF".getBytes(StandardCharsets.UTF_8))
            .andExpect(status().isUnsupportedMediaType())
            .andExpect(jsonPath("$.error").value("INVALID_FILE_TYPE"));

        upload(jwtA, "corrupt.pdf", "%PDF-1.7\n this is not really a pdf".getBytes(StandardCharsets.US_ASCII))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("INVALID_PDF"));

        assertThat(documents.countByOrganizationId(orgA)).isZero();
    }

    @Test
    void eleventhDocumentIsRejected() throws Exception {
        byte[] pdf = TestPdfs.pdfWithPages(1);
        for (int i = 1; i <= 10; i++) {
            upload(jwtA, "Doc_" + i + ".pdf", pdf).andExpect(status().isCreated());
        }

        upload(jwtA, "Doc_11.pdf", pdf)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value("DOCUMENT_LIMIT_EXCEEDED"));
        assertThat(documents.countByOrganizationId(orgA)).isEqualTo(10);
    }

    @Test
    void deleteRemovesChunksAndFileAndOtherOrgsGet404() throws Exception {
        String body = upload(jwtA, "Attendance_Policy.pdf", TestPdfs.pdfWithPages(2))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID docId = UUID.fromString(json.readTree(body).path("id").asText());

        // Org B can neither see nor delete org A's document, and learns nothing about it.
        mvc.perform(get("/api/dashboard/documents").header(HttpHeaders.AUTHORIZATION, bearer(jwtB)))
            .andExpect(jsonPath("$.documents.length()").value(0));
        mvc.perform(delete("/api/dashboard/documents/" + docId).header(HttpHeaders.AUTHORIZATION, bearer(jwtB)))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("DOCUMENT_NOT_FOUND"));
        assertThat(chunks.countByOrganizationIdAndDocumentId(orgA, docId)).isPositive();

        mvc.perform(delete("/api/dashboard/documents/" + docId).header(HttpHeaders.AUTHORIZATION, bearer(jwtA)))
            .andExpect(status().isNoContent());
        assertThat(documents.findById(docId)).isEmpty();
        assertThat(chunks.countByOrganizationIdAndDocumentId(orgA, docId)).isZero();
        assertThat(storage.exists(orgA, docId)).isFalse();

        mvc.perform(delete("/api/dashboard/documents/" + docId).header(HttpHeaders.AUTHORIZATION, bearer(jwtA)))
            .andExpect(status().isNotFound());
    }

    @Test
    void processingFailuresEndInFailedWithAReasonNotStuckInProcessing() throws Exception {
        fakeEmbeddings.setFailing(true);
        upload(jwtA, "Expense_Policy.pdf", TestPdfs.pdfWithPages(1))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("FAILED"))
            .andExpect(jsonPath("$.errorMessage").value(DocumentIngestionService.EMBEDDING_FAILED_REASON))
            .andExpect(jsonPath("$.chunkCount").value(0));
        fakeEmbeddings.setFailing(false);

        upload(jwtA, "Scanned.pdf", TestPdfs.pdf(List.of("")))      // a page with no text layer
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("FAILED"))
            .andExpect(jsonPath("$.errorMessage").value(DocumentIngestionService.NO_TEXT_REASON));

        mvc.perform(get("/api/dashboard/documents").header(HttpHeaders.AUTHORIZATION, bearer(jwtA)))
            .andExpect(jsonPath("$.documents[*].status").value(org.hamcrest.Matchers.everyItem(
                org.hamcrest.Matchers.is("FAILED"))))
            .andExpect(jsonPath("$.documents[*].errorMessage").value(org.hamcrest.Matchers.everyItem(
                org.hamcrest.Matchers.notNullValue())));
        assertThat(chunks.countByOrganizationId(orgA)).isZero();
    }

    // ---------------------------------------------------------------- helpers

    @Test
    void aFailedDocumentCanBeRetriedFromItsStoredPdf() throws Exception {
        fakeEmbeddings.setFailing(true);
        String body = upload(jwtA, "Expense_Policy.pdf", TestPdfs.pdfWithPages(2))
            .andExpect(jsonPath("$.status").value("FAILED"))
            .andReturn().getResponse().getContentAsString();
        UUID docId = UUID.fromString(json.readTree(body).path("id").asText());

        // Still failing: a retry fails again, with the reason, and can be retried again.
        retry(jwtA, docId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("FAILED"))
            .andExpect(jsonPath("$.errorMessage").value(DocumentIngestionService.EMBEDDING_FAILED_REASON));

        fakeEmbeddings.setFailing(false);
        retry(jwtB, docId)                                   // another organization's document
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("DOCUMENT_NOT_FOUND"));
        retry(jwtA, docId)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(docId.toString()))
            .andExpect(jsonPath("$.status").value("READY"))
            .andExpect(jsonPath("$.errorMessage").doesNotExist())
            .andExpect(jsonPath("$.chunkCount").value(org.hamcrest.Matchers.greaterThan(0)));
        long chunkCount = chunks.countByOrganizationIdAndDocumentId(orgA, docId);

        retry(jwtA, docId)                                   // only FAILED documents
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value("DOCUMENT_NOT_FAILED"));
        assertThat(chunks.countByOrganizationIdAndDocumentId(orgA, docId)).isEqualTo(chunkCount);
        mvc.perform(get("/api/dashboard/documents").header(HttpHeaders.AUTHORIZATION, bearer(jwtA)))
            .andExpect(jsonPath("$.documents.length()").value(1));
    }

    @Test
    void aFailedDocumentWhoseFileIsGoneMustBeUploadedAgain() throws Exception {
        String body = upload(jwtA, "Scanned.pdf", TestPdfs.pdf(List.of("")))
            .andExpect(jsonPath("$.status").value("FAILED"))
            .andReturn().getResponse().getContentAsString();
        UUID docId = UUID.fromString(json.readTree(body).path("id").asText());
        storage.delete(orgA, docId);

        retry(jwtA, docId)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value("DOCUMENT_FILE_MISSING"));
    }

    @Test
    void theStaleSweeperMeasuresFromTheLatestAttemptNotTheUpload() throws Exception {
        String body = upload(jwtA, "Expense_Policy.pdf", TestPdfs.pdfWithPages(1))
            .andExpect(jsonPath("$.status").value("READY"))
            .andReturn().getResponse().getContentAsString();
        UUID docId = UUID.fromString(json.readTree(body).path("id").asText());
        // Uploaded long ago, but a retry started just now: not stale.
        jdbc.update("update documents set status = 'PROCESSING', uploaded_at = ?, processing_started_at = now() "
            + "where id = ?", java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(2))), docId);
        sweeper.failStaleDocuments();
        assertThat(documents.findById(docId)).get().extracting(Document::getStatus).isEqualTo(DocumentStatus.PROCESSING);

        jdbc.update("update documents set processing_started_at = ? where id = ?",
            java.sql.Timestamp.from(Instant.now().minus(Duration.ofHours(1))), docId);
        sweeper.failStaleDocuments();
        assertThat(documents.findById(docId)).get().extracting(Document::getStatus).isEqualTo(DocumentStatus.FAILED);
    }

    private ResultActions retry(String jwt, UUID docId) throws Exception {
        return mvc.perform(post("/api/dashboard/documents/" + docId + "/retry")
            .header(HttpHeaders.AUTHORIZATION, bearer(jwt)));
    }

    private ResultActions upload(String jwt, String filename, byte[] content) throws Exception {
        return mvc.perform(multipart("/api/dashboard/documents")
            .file(new MockMultipartFile("file", filename, "application/pdf", content))
            .header(HttpHeaders.AUTHORIZATION, bearer(jwt)));
    }

    private AuthResponse register(String name) {
        AuthResponse response = authService.register(new RegisterRequest(
            name, "kb-" + UUID.randomUUID() + "@example.test", "a-long-test-password"));
        createdOrgs.add(response.organization().id());
        return response;
    }

    private static String bearer(String jwt) {
        return "Bearer " + jwt;
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("kb-storage-test-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
