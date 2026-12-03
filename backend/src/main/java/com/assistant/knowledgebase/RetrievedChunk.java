package com.assistant.knowledgebase;

import java.util.UUID;

/**
 * One retrieved chunk with its source reference and scores.
 *
 * @param vectorScore  cosine similarity between question and chunk embeddings (1 = identical)
 * @param keywordScore full-text rank of the question's terms in the chunk, in [0, 1)
 * @param score        weighted hybrid of the two, used for ranking and the relevance threshold
 */
public record RetrievedChunk(
    UUID chunkId,
    UUID documentId,
    String documentName,
    int pageNumber,
    String text,
    double vectorScore,
    double keywordScore,
    double score) {

    /** Citation in the format the answers use: {@code DocumentName.pdf — Page N}. */
    public String citation() {
        return documentName + " — Page " + pageNumber;
    }
}
