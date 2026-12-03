package com.assistant.knowledgebase;

import com.assistant.common.ApiException;
import com.assistant.config.AppProperties;
import com.assistant.knowledgebase.ChunkRepository.DocumentChunkCount;
import com.assistant.knowledgebase.KnowledgeBaseDtos.DocumentList;
import com.assistant.knowledgebase.KnowledgeBaseDtos.DocumentView;
import com.assistant.knowledgebase.KnowledgeBaseDtos.Limits;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Listing, reading and deleting an organization's documents. Always scoped by organization id. */
@Service
public class KnowledgeBaseService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBaseService.class);

    private final DocumentRepository documents;
    private final ChunkRepository chunks;
    private final DocumentStorage storage;
    private final TransactionTemplate tx;
    private final AppProperties.KnowledgeBase limits;

    public KnowledgeBaseService(DocumentRepository documents, ChunkRepository chunks, DocumentStorage storage,
                                PlatformTransactionManager transactionManager, AppProperties props) {
        this.documents = documents;
        this.chunks = chunks;
        this.storage = storage;
        this.tx = new TransactionTemplate(transactionManager);
        this.limits = props.knowledgeBase();
    }

    public DocumentList list(UUID organizationId) {
        return tx.execute(status -> {
            Map<UUID, Long> chunkCounts = chunks.countChunksPerDocument(organizationId).stream()
                .collect(Collectors.toMap(DocumentChunkCount::getDocumentId, DocumentChunkCount::getChunkCount));
            List<DocumentView> views = documents.findAllByOrganizationIdOrderByUploadedAtDesc(organizationId).stream()
                .map(d -> DocumentView.of(d, chunkCounts.getOrDefault(d.getId(), 0L)))
                .toList();
            return new DocumentList(views, new Limits(views.size(), limits.maxDocuments(), limits.maxPages(),
                limits.maxFileSize().toBytes()));
        });
    }

    /**
     * One document of this organization. A document belonging to another organization is
     * reported exactly like a missing one (404), so ids can't be probed.
     */
    public DocumentView get(UUID organizationId, UUID documentId) {
        return tx.execute(status -> {
            Document document = findOwn(organizationId, documentId);
            return DocumentView.of(document, chunks.countByOrganizationIdAndDocumentId(organizationId, documentId));
        });
    }

    /**
     * Deletes the document, its chunks and its stored file. A document belonging to another
     * organization is reported exactly like a missing one (404), so ids can't be probed.
     */
    public void delete(UUID organizationId, UUID documentId) {
        tx.executeWithoutResult(status -> {
            Document document = findOwn(organizationId, documentId);
            chunks.deleteByOrganizationIdAndDocumentId(organizationId, documentId);
            documents.delete(document);
        });
        try {
            storage.delete(organizationId, documentId);
        } catch (IOException e) {
            // The database rows are gone, so the document is deleted for the user; log the orphan file.
            log.warn("Deleted document {} but could not remove its stored file", documentId, e);
        }
    }

    private Document findOwn(UUID organizationId, UUID documentId) {
        return documents.findByIdAndOrganizationId(documentId, organizationId)
            .orElseThrow(() -> ApiException.notFound("DOCUMENT_NOT_FOUND", "Document not found."));
    }
}
