package com.assistant.knowledgebase;

import com.assistant.common.ApiException;
import com.assistant.config.AppProperties;
import com.assistant.knowledgebase.EmbeddingClient.Embedding;
import com.assistant.knowledgebase.KnowledgeBaseDtos.DocumentView;
import com.assistant.knowledgebase.PdfTextExtractor.PdfReadException;
import com.assistant.knowledgebase.TextChunker.TextChunk;
import com.assistant.tenant.OrganizationRepository;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * Upload pipeline: validate → record the document as PROCESSING → store the file →
 * extract text per page → chunk → embed → save chunks and mark READY.
 *
 * <p>Validation failures are rejected with a 4xx and leave nothing behind. Once the
 * document row exists, any later failure marks it FAILED with a user-safe reason, so it
 * never stays in PROCESSING. Processing is synchronous within the upload request (an MVP
 * choice; production would hand it to a queue). Database work happens in short
 * transactions, never while waiting on Bedrock, to keep the small Neon pool free.
 */
@Service
public class DocumentIngestionService {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestionService.class);
    private static final int PDF_HEADER_SEARCH_BYTES = 1024;

    static final String NO_TEXT_REASON =
        "No extractable text was found in this PDF. Scanned or image-only PDFs aren't supported (no OCR).";
    static final String EXTRACTION_FAILED_REASON = "Text could not be extracted from this PDF.";
    static final String EMBEDDING_FAILED_REASON =
        "The embedding service is unavailable or rejected the request. Retry once it is available again.";
    static final String UNEXPECTED_FAILURE_REASON =
        "Processing failed due to an unexpected error. Retry, or delete the document and upload it again.";

    private final DocumentRepository documents;
    private final ChunkRepository chunks;
    private final OrganizationRepository organizations;
    private final PdfTextExtractor pdfExtractor;
    private final TextChunker chunker;
    private final EmbeddingClient embeddingClient;
    private final DocumentStorage storage;
    private final TransactionTemplate tx;
    private final AppProperties.KnowledgeBase limits;
    private final ExecutorService embeddingPool;

    public DocumentIngestionService(DocumentRepository documents, ChunkRepository chunks,
                                    OrganizationRepository organizations, PdfTextExtractor pdfExtractor,
                                    TextChunker chunker, EmbeddingClient embeddingClient,
                                    DocumentStorage storage, PlatformTransactionManager transactionManager,
                                    AppProperties props) {
        this.documents = documents;
        this.chunks = chunks;
        this.organizations = organizations;
        this.pdfExtractor = pdfExtractor;
        this.chunker = chunker;
        this.embeddingClient = embeddingClient;
        this.storage = storage;
        this.tx = new TransactionTemplate(transactionManager);
        this.limits = props.knowledgeBase();
        AtomicInteger threadNumber = new AtomicInteger();
        this.embeddingPool = Executors.newFixedThreadPool(limits.embeddingConcurrency(), r -> {
            Thread t = new Thread(r, "embedding-" + threadNumber.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void shutdown() {
        embeddingPool.shutdownNow();
    }

    public DocumentView upload(UUID organizationId, MultipartFile file) {
        // Cheap check first so a full knowledge base doesn't pay for PDF parsing.
        // The authoritative check runs again under a row lock when the document is created.
        ensureBelowDocumentLimit(documents.countByOrganizationId(organizationId));

        byte[] content = validatedContent(file);
        int pageCount;
        try {
            pageCount = pdfExtractor.countPages(content);
        } catch (PdfReadException e) {
            throw ApiException.badRequest("INVALID_PDF", e.getMessage());
        }
        if (pageCount == 0) {
            throw ApiException.badRequest("INVALID_PDF", "The PDF has no pages.");
        }
        if (pageCount > limits.maxPages()) {
            throw ApiException.badRequest("PAGE_LIMIT_EXCEEDED",
                "PDF has " + pageCount + " pages; maximum is " + limits.maxPages() + ".");
        }

        String filename = sanitizeFilename(file.getOriginalFilename());
        Document document = tx.execute(status -> {
            organizations.findByIdForUpdate(organizationId)
                .orElseThrow(() -> ApiException.unauthorized("UNAUTHORIZED", "This organization no longer exists."));
            ensureBelowDocumentLimit(documents.countByOrganizationId(organizationId));
            return documents.save(new Document(organizationId, filename, pageCount, content.length));
        });

        process(document, content);

        return tx.execute(status -> documents.findByIdAndOrganizationId(document.getId(), organizationId)
            .map(d -> DocumentView.of(d, chunks.countByOrganizationIdAndDocumentId(organizationId, d.getId())))
            .orElseThrow(() -> ApiException.notFound("DOCUMENT_NOT_FOUND", "The document was deleted during processing.")));
    }

    /**
     * Processes a FAILED document again from the PDF stored at upload, e.g. after the embedding
     * service was down. The document keeps its ID, name and place in the list; it ends READY, or
     * FAILED with a new reason. Any other status is a 409, and so is a missing stored file.
     */
    public DocumentView retry(UUID organizationId, UUID documentId) {
        Document document = tx.execute(status -> {
            // Same lock as an upload: two retries of one document can't run at once.
            organizations.findByIdForUpdate(organizationId)
                .orElseThrow(() -> ApiException.unauthorized("UNAUTHORIZED", "This organization no longer exists."));
            Document d = documents.findByIdAndOrganizationId(documentId, organizationId)
                .orElseThrow(() -> ApiException.notFound("DOCUMENT_NOT_FOUND", "Document not found."));
            if (d.getStatus() != DocumentStatus.FAILED) {
                throw ApiException.conflict("DOCUMENT_NOT_FAILED", d.getStatus() == DocumentStatus.READY
                    ? "This document is already processed." : "This document is still being processed.");
            }
            if (!storage.exists(organizationId, documentId)) {
                throw ApiException.conflict("DOCUMENT_FILE_MISSING",
                    "The original file is no longer stored. Delete the document and upload it again.");
            }
            chunks.deleteByOrganizationIdAndDocumentId(organizationId, documentId);
            d.markRetrying();
            return d;
        });

        byte[] content;
        try {
            content = storage.read(organizationId, documentId);
        } catch (IOException e) {
            log.error("Could not read the stored PDF of document {} (org {})", documentId, organizationId, e);
            markFailed(document, UNEXPECTED_FAILURE_REASON);
            return view(organizationId, documentId);
        }
        log.info("Retrying document {} (org {})", documentId, organizationId);
        process(document, content);
        return view(organizationId, documentId);
    }

    private DocumentView view(UUID organizationId, UUID documentId) {
        return tx.execute(status -> documents.findByIdAndOrganizationId(documentId, organizationId)
            .map(d -> DocumentView.of(d, chunks.countByOrganizationIdAndDocumentId(organizationId, d.getId())))
            .orElseThrow(() -> ApiException.notFound("DOCUMENT_NOT_FOUND", "The document was deleted during processing.")));
    }

    // ------------------------------------------------------------------ processing

    private void process(Document document, byte[] content) {
        long started = System.currentTimeMillis();
        UUID organizationId = document.getOrganizationId();
        try {
            storage.store(organizationId, document.getId(), content);

            List<PageText> pages;
            try {
                pages = pdfExtractor.extractPages(content);
            } catch (IOException | RuntimeException e) {
                throw new ProcessingFailure(EXTRACTION_FAILED_REASON, e);
            }
            List<TextChunk> textChunks = chunker.chunk(pages);
            if (textChunks.isEmpty()) {
                throw new ProcessingFailure(NO_TEXT_REASON, null);
            }

            List<Embedding> embeddings = embedAll(textChunks);

            List<Chunk> entities = new ArrayList<>(textChunks.size());
            for (int i = 0; i < textChunks.size(); i++) {
                TextChunk c = textChunks.get(i);
                Embedding e = embeddings.get(i);
                int tokenCount = e.inputTokens() > 0 ? e.inputTokens() : c.estimatedTokens();
                entities.add(new Chunk(document.getId(), organizationId, i, c.pageNumber(), c.text(), tokenCount, e.vector()));
            }
            tx.executeWithoutResult(status -> {
                chunks.saveAll(entities);
                documents.findByIdAndOrganizationId(document.getId(), organizationId).ifPresent(Document::markReady);
            });
            log.info("Ingested document {} (org {}): {} pages, {} chunks in {} ms", document.getId(),
                organizationId, pages.size(), entities.size(), System.currentTimeMillis() - started);
        } catch (ProcessingFailure e) {
            log.warn("Document {} (org {}) failed: {}", document.getId(), organizationId, e.getMessage(), e.getCause());
            markFailed(document, e.getMessage());
        } catch (EmbeddingException e) {
            log.error("Embedding failed for document {} (org {})", document.getId(), organizationId, e);
            markFailed(document, EMBEDDING_FAILED_REASON);
        } catch (Exception e) {
            log.error("Unexpected failure processing document {} (org {})", document.getId(), organizationId, e);
            markFailed(document, UNEXPECTED_FAILURE_REASON);
        }
    }

    /** Embeds all chunks with bounded parallelism, preserving chunk order. */
    private List<Embedding> embedAll(List<TextChunk> textChunks) {
        List<CompletableFuture<Embedding>> futures = textChunks.stream()
            .map(c -> CompletableFuture.supplyAsync(() -> embeddingClient.embed(c.text()), embeddingPool))
            .toList();
        try {
            return futures.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            futures.forEach(f -> f.cancel(true));
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }

    private void markFailed(Document document, String reason) {
        try {
            tx.executeWithoutResult(status -> documents
                .findByIdAndOrganizationId(document.getId(), document.getOrganizationId())
                .ifPresent(d -> d.markFailed(reason)));
        } catch (RuntimeException e) {
            log.error("Could not mark document {} as FAILED", document.getId(), e);
        }
    }

    // ------------------------------------------------------------------ validation

    private void ensureBelowDocumentLimit(long existingDocuments) {
        if (existingDocuments >= limits.maxDocuments()) {
            throw new ApiException(HttpStatus.CONFLICT, "DOCUMENT_LIMIT_EXCEEDED",
                "Your knowledge base already has " + existingDocuments + " documents; maximum is "
                    + limits.maxDocuments() + ". Delete a document to upload another.");
        }
    }

    private byte[] validatedContent(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw ApiException.badRequest("EMPTY_FILE", "The uploaded file is empty.");
        }
        long maxBytes = limits.maxFileSize().toBytes();
        if (file.getSize() > maxBytes) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE",
                "File is " + megabytes(file.getSize()) + "; maximum is " + megabytes(maxBytes) + ".");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("UPLOAD_FAILED", "The upload could not be read. Please try again.");
        }
        if (!hasPdfHeader(content)) {
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "INVALID_FILE_TYPE",
                "Only PDF files are accepted.");
        }
        return content;
    }

    /** PDF files start with "%PDF-" (readers accept it anywhere in the first 1024 bytes). */
    static boolean hasPdfHeader(byte[] content) {
        String head = new String(content, 0, Math.min(content.length, PDF_HEADER_SEARCH_BYTES),
            StandardCharsets.ISO_8859_1);
        return head.contains("%PDF-");
    }

    /** Display name only (never used in storage paths): last path segment, no control chars. */
    static String sanitizeFilename(String original) {
        String name = original == null ? "" : original;
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        name = name.replaceAll("\\p{Cntrl}", "").strip();
        if (name.isEmpty()) {
            name = "document.pdf";
        }
        if (name.length() > 255) {
            String extension = name.toLowerCase(Locale.ROOT).endsWith(".pdf") ? ".pdf" : "";
            name = name.substring(0, 255 - extension.length()) + extension;
        }
        return name;
    }

    private static String megabytes(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        return (mb == Math.floor(mb) ? String.format(Locale.ROOT, "%.0f", mb) : String.format(Locale.ROOT, "%.1f", mb)) + " MB";
    }

    /** A processing failure whose message is safe to show to the user. */
    private static class ProcessingFailure extends RuntimeException {
        ProcessingFailure(String userMessage, Throwable cause) {
            super(userMessage, cause);
        }
    }
}
