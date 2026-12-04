package com.assistant.dashboard;

import com.assistant.auth.OrgPrincipal;
import com.assistant.knowledgebase.DocumentIngestionService;
import com.assistant.knowledgebase.KnowledgeBaseDtos.DocumentList;
import com.assistant.knowledgebase.KnowledgeBaseDtos.DocumentView;
import com.assistant.knowledgebase.KnowledgeBaseService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Knowledge base management. The organization always comes from the JWT. */
@RestController
@RequestMapping("/api/dashboard/documents")
public class DocumentController {

    private final DocumentIngestionService ingestion;
    private final KnowledgeBaseService knowledgeBase;

    public DocumentController(DocumentIngestionService ingestion, KnowledgeBaseService knowledgeBase) {
        this.ingestion = ingestion;
        this.knowledgeBase = knowledgeBase;
    }

    @GetMapping
    public DocumentList list(@AuthenticationPrincipal OrgPrincipal principal) {
        return knowledgeBase.list(principal.organizationId());
    }

    /**
     * Uploads and processes a PDF (multipart field {@code file}). Returns 201 with the
     * document, whose status is READY, or FAILED with an {@code errorMessage} if processing
     * failed after the upload was accepted.
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public DocumentView upload(@AuthenticationPrincipal OrgPrincipal principal,
                               @RequestParam("file") MultipartFile file) {
        return ingestion.upload(principal.organizationId(), file);
    }

    /** One document, e.g. to poll its status. Another organization's document is a 404. */
    @GetMapping("/{id}")
    public DocumentView get(@AuthenticationPrincipal OrgPrincipal principal, @PathVariable UUID id) {
        return knowledgeBase.get(principal.organizationId(), id);
    }

    /**
     * Processes a FAILED document again from its stored PDF. Returns the document, READY or
     * FAILED with a new reason; 409 if it isn't FAILED.
     */
    @PostMapping("/{id}/retry")
    public DocumentView retry(@AuthenticationPrincipal OrgPrincipal principal, @PathVariable UUID id) {
        return ingestion.retry(principal.organizationId(), id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal OrgPrincipal principal, @PathVariable UUID id) {
        knowledgeBase.delete(principal.organizationId(), id);
    }
}
