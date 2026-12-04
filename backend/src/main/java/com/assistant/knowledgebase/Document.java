package com.assistant.knowledgebase;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;

/** An uploaded PDF in an organization's knowledge base. */
@Entity
@Table(name = "documents")
public class Document {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(nullable = false, length = 255)
    private String filename;

    @Column(name = "page_count")
    private Integer pageCount;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DocumentStatus status;

    @Column(name = "error_message", columnDefinition = "text")
    private String errorMessage;

    @CreationTimestamp
    @Column(name = "uploaded_at", nullable = false, updatable = false)
    private Instant uploadedAt;

    /** When the current processing attempt began: the upload, or the latest retry. */
    @Column(name = "processing_started_at", nullable = false)
    private Instant processingStartedAt;

    protected Document() {
    }

    public Document(UUID organizationId, String filename, Integer pageCount, long sizeBytes) {
        this.organizationId = organizationId;
        this.filename = filename;
        this.pageCount = pageCount;
        this.sizeBytes = sizeBytes;
        this.status = DocumentStatus.PROCESSING;
        this.processingStartedAt = Instant.now();
    }

    /** Starts another processing attempt for a FAILED document. */
    public void markRetrying() {
        this.status = DocumentStatus.PROCESSING;
        this.errorMessage = null;
        this.processingStartedAt = Instant.now();
    }

    public void markReady() {
        this.status = DocumentStatus.READY;
        this.errorMessage = null;
    }

    public void markFailed(String reason) {
        this.status = DocumentStatus.FAILED;
        this.errorMessage = reason;
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public String getFilename() { return filename; }
    public Integer getPageCount() { return pageCount; }
    public long getSizeBytes() { return sizeBytes; }
    public DocumentStatus getStatus() { return status; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getUploadedAt() { return uploadedAt; }
}
