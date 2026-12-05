package com.assistant.knowledgebase;

import com.assistant.common.ApiException;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.ResolvedAssistant;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Opens the page an answer cited (no login): the "[1]" links in the widget and on the assistant
 * page point here. Only a link this server signed for that token, document and page works, and
 * only until it expires ({@link PublicDocumentLinks}). The response is a one-page PDF holding just
 * the cited page, so the rest of the organization's documents are never served to visitors.
 *
 * <p>A link that wasn't signed here, or names another organization's document, gets 404, exactly
 * like a document that doesn't exist.
 */
@RestController
@RequestMapping("/api/public/assistants")
public class PublicDocumentController {

    private final AssistantService assistantService;
    private final DocumentRepository documents;
    private final DocumentStorage storage;
    private final PublicDocumentLinks links;

    public PublicDocumentController(AssistantService assistantService, DocumentRepository documents,
                                    DocumentStorage storage, PublicDocumentLinks links) {
        this.assistantService = assistantService;
        this.documents = documents;
        this.storage = storage;
        this.links = links;
    }

    @GetMapping("/{token}/documents/{documentId}/pages/{page}")
    public ResponseEntity<byte[]> openPage(@PathVariable String token, @PathVariable UUID documentId,
                                           @PathVariable int page,
                                           @RequestParam(required = false) Long expires,
                                           @RequestParam(required = false) String signature) {
        switch (links.check(token, documentId, page, expires, signature)) {
            case INVALID -> throw notFound();
            case EXPIRED -> throw new ApiException(HttpStatus.GONE, "LINK_EXPIRED",
                "This link has expired. Ask the question again to get a new one.");
            case VALID -> { }
        }
        ResolvedAssistant assistant = assistantService.resolveOrThrow(token); // 401 once the token is replaced
        Document document = documents.findByIdAndOrganizationId(documentId, assistant.organizationId())
            .filter(d -> d.getStatus() == DocumentStatus.READY)
            .orElseThrow(PublicDocumentController::notFound);
        byte[] onePage;
        try {
            onePage = onePage(storage.read(assistant.organizationId(), documentId), page, document.getFilename());
        } catch (IOException e) {
            throw notFound();
        }
        if (onePage == null) {
            throw notFound();
        }
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                .filename(document.getFilename().replaceFirst("(?i)\\.pdf$", "") + "-page-" + page + ".pdf")
                .build().toString())
            .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate())
            .body(onePage);
    }

    /** A new PDF holding only {@code page} (1-based) of {@code pdf}, or null if there is no such page. */
    static byte[] onePage(byte[] pdf, int page, String filename) throws IOException {
        try (PDDocument source = Loader.loadPDF(pdf); PDDocument out = new PDDocument()) {
            if (page < 1 || page > source.getNumberOfPages()) {
                return null;
            }
            out.importPage(source.getPage(page - 1));
            out.getDocumentInformation().setTitle(filename + " — Page " + page);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            out.save(bytes);
            return bytes.toByteArray();
        }
    }

    private static ApiException notFound() {
        return ApiException.notFound("DOCUMENT_NOT_FOUND", "This document is no longer available.");
    }
}
