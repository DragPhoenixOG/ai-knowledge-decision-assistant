package com.assistant.knowledgebase;

import com.assistant.common.ApiException;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.ResolvedAssistant;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Opens a document an answer cited (no login): the "[1]" links in the widget and on the
 * assistant page point here. The assistant token identifies the organization, and only that
 * organization's READY documents are served; any other ID is a 404, exactly like a missing one.
 *
 * <p>This makes an organization's uploaded PDFs readable by anyone who has its assistant token,
 * which is public by design (it is in the embed snippet). The answers already quote these
 * documents to the same visitors.
 */
@RestController
@RequestMapping("/api/public/assistants")
public class PublicDocumentController {

    private final AssistantService assistantService;
    private final DocumentRepository documents;
    private final DocumentStorage storage;

    public PublicDocumentController(AssistantService assistantService, DocumentRepository documents,
                                    DocumentStorage storage) {
        this.assistantService = assistantService;
        this.documents = documents;
        this.storage = storage;
    }

    @GetMapping("/{token}/documents/{documentId}")
    public ResponseEntity<byte[]> open(@PathVariable String token, @PathVariable UUID documentId) {
        ResolvedAssistant assistant = assistantService.resolveOrThrow(token);
        Document document = documents.findByIdAndOrganizationId(documentId, assistant.organizationId())
            .filter(d -> d.getStatus() == DocumentStatus.READY)
            .orElseThrow(PublicDocumentController::notFound);
        byte[] pdf;
        try {
            pdf = storage.read(assistant.organizationId(), documentId);
        } catch (IOException e) {
            throw notFound();
        }
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_PDF)
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.inline().filename(document.getFilename()).build().toString())
            .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate())
            .body(pdf);
    }

    private static ApiException notFound() {
        return ApiException.notFound("DOCUMENT_NOT_FOUND", "This document is no longer available.");
    }
}
