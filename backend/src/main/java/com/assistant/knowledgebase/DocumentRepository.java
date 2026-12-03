package com.assistant.knowledgebase;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Every method is scoped by organization id. Callers pass the id from the authenticated
 * principal, never from request input, so one org can never see another's documents.
 */
public interface DocumentRepository extends JpaRepository<Document, UUID> {

    List<Document> findAllByOrganizationIdOrderByUploadedAtDesc(UUID organizationId);

    /** Returns empty both when the document doesn't exist and when it belongs to another org. */
    Optional<Document> findByIdAndOrganizationId(UUID id, UUID organizationId);

    long countByOrganizationId(UUID organizationId);
}
