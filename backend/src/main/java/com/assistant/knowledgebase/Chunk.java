package com.assistant.knowledgebase;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Array;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A retrievable piece of a document, with its embedding.
 *
 * <p>{@code organizationId} duplicates the owning document's organization on purpose:
 * retrieval filters on it directly in SQL instead of trusting a join. A composite
 * foreign key guarantees it always matches the document's organization.
 *
 * <p>The generated {@code text_search} tsvector column is maintained by Postgres and
 * deliberately not mapped here.
 */
@Entity
@Table(name = "chunks")
public class Chunk {

    /** Output size of Titan Text Embeddings v2 (its default); matches vector(1024). */
    public static final int EMBEDDING_DIMENSIONS = 1024;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "document_id", nullable = false, updatable = false)
    private UUID documentId;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(name = "chunk_index", nullable = false)
    private int chunkIndex;

    @Column(name = "page_number", nullable = false)
    private int pageNumber;

    @Column(name = "chunk_text", nullable = false, columnDefinition = "text")
    private String chunkText;

    @Column(name = "token_count", nullable = false)
    private int tokenCount;

    @JdbcTypeCode(SqlTypes.VECTOR)
    @Array(length = EMBEDDING_DIMENSIONS)
    @Column(nullable = false)
    private float[] embedding;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Chunk() {
    }

    public Chunk(UUID documentId, UUID organizationId, int chunkIndex, int pageNumber,
                 String chunkText, int tokenCount, float[] embedding) {
        this.documentId = documentId;
        this.organizationId = organizationId;
        this.chunkIndex = chunkIndex;
        this.pageNumber = pageNumber;
        this.chunkText = chunkText;
        this.tokenCount = tokenCount;
        this.embedding = embedding;
    }

    public UUID getId() { return id; }
    public UUID getDocumentId() { return documentId; }
    public UUID getOrganizationId() { return organizationId; }
    public int getChunkIndex() { return chunkIndex; }
    public int getPageNumber() { return pageNumber; }
    public String getChunkText() { return chunkText; }
    public int getTokenCount() { return tokenCount; }
    public float[] getEmbedding() { return embedding; }
    public Instant getCreatedAt() { return createdAt; }
}
