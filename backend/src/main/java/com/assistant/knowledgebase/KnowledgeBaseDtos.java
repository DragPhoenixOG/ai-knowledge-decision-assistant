package com.assistant.knowledgebase;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Response bodies for the dashboard's knowledge base endpoints. */
public final class KnowledgeBaseDtos {

    private KnowledgeBaseDtos() {
    }

    public record DocumentView(
        UUID id,
        String filename,
        Integer pageCount,
        long sizeBytes,
        DocumentStatus status,
        /** Why processing failed; null unless status is FAILED. */
        String errorMessage,
        Instant uploadedAt,
        long chunkCount) {

        static DocumentView of(Document d, long chunkCount) {
            return new DocumentView(d.getId(), d.getFilename(), d.getPageCount(), d.getSizeBytes(),
                d.getStatus(), d.getErrorMessage(), d.getUploadedAt(), chunkCount);
        }
    }

    /** Limits shown in the dashboard, e.g. "3/10 documents". */
    public record Limits(long documentCount, int maxDocuments, int maxPages, long maxFileSizeBytes) {
    }

    public record DocumentList(List<DocumentView> documents, Limits limits) {
    }
}
