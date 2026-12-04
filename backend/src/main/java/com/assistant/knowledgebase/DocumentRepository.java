package com.assistant.knowledgebase;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Every tenant-facing method is scoped by organization id. Callers pass the id from the
 * authenticated principal, never from request input, so one org can never see another's
 * documents.
 */
public interface DocumentRepository extends JpaRepository<Document, UUID> {

    List<Document> findAllByOrganizationIdOrderByUploadedAtDesc(UUID organizationId);

    /** Returns empty both when the document doesn't exist and when it belongs to another org. */
    Optional<Document> findByIdAndOrganizationId(UUID id, UUID organizationId);

    long countByOrganizationId(UUID organizationId);

    /**
     * Maintenance across all organizations (not tenant-facing): fails documents stuck in
     * PROCESSING, e.g. because the server restarted mid-upload.
     */
    @Modifying
    @Query("""
        update Document d
           set d.status = com.assistant.knowledgebase.DocumentStatus.FAILED, d.errorMessage = :reason
         where d.status = com.assistant.knowledgebase.DocumentStatus.PROCESSING
           and d.processingStartedAt < :cutoff""")
    int failStaleProcessing(@Param("cutoff") Instant cutoff, @Param("reason") String reason);
}
